package org.eclipse.edc.extension.common.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.edc.connector.controlplane.asset.spi.domain.Asset;
import org.eclipse.edc.connector.controlplane.query.asset.AssetPropertyLookup;
import org.eclipse.edc.extension.common.rdf.RdfProjection;
import org.eclipse.edc.extension.common.sparql.ISparqlClient;
import org.eclipse.edc.extension.common.sparql.SparqlResultsJson;
import org.eclipse.edc.query.CriterionOperatorRegistryImpl;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.query.Criterion;
import org.eclipse.edc.spi.query.CriterionOperatorRegistry;
import org.eclipse.edc.spi.query.QuerySpec;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.store.ReflectionBasedQueryResolver;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

public abstract class AbstractSparqlStore<T> {

    protected final ISparqlClient sparqlClient;
    protected final TypeManager typeManager;
    protected final String namedGraphIri;
    protected final String baseNsIri;
    protected final Monitor monitor;
    protected final QueryBuilder queryBuilder;

    /** Mapper for the entity JSON when the store needs its own (FN-20); null = the TypeManager's. */
    private ObjectMapper jsonMapper;

    /**
     * D92: when set, every write also stores the entity as RDF triples in its own named graph
     * (the meta-subject IRI), and listings whose criteria are all in {@link #pushDown} run in
     * SPARQL with their offset and limit. Null: the JSON literal only, as in the measured layout.
     */
    private RdfProjection<T> rdf;
    private Function<T, List<String>> rdfLinks = e -> List.of();
    private final Map<String, Function<String, String>> pushDown = new HashMap<>();

    /**
     * Turns query criteria into predicates (FN-2). The same registry the runtime provides:
     * the defaults (RuntimeCoreServicesExtension.java:111, EDC 0.15.1) plus the asset property
     * lookup that the control plane registers (ControlPlaneDefaultServicesExtension.java:63).
     */
    protected static final CriterionOperatorRegistry CRITERION_OPERATORS = criterionOperators();

    /** Criterion names that select an entity by its id, so a query can read just that entity. */
    private static final Set<String> ID_PROPERTIES = Set.of("id", Asset.PROPERTY_ID);

    public AbstractSparqlStore(ISparqlClient sparqlClient, TypeManager typeManager, String namedGraphIri, String baseNsIri, Monitor monitor, StoreEntity storeEntity) {
        this.monitor = monitor;
        this.sparqlClient = Objects.requireNonNull(sparqlClient);
        this.typeManager =  Objects.requireNonNull(typeManager);
        // Named Graph IRI
        this.namedGraphIri =  Objects.requireNonNull(namedGraphIri);
        // Default IRI (base)
        this.baseNsIri = Objects.requireNonNull(baseNsIri);
        queryBuilder = new QueryBuilder(storeEntity);
    }

   public String getNamedGraphIri() {
        return namedGraphIri;
   }

   public String getBaseNsIri() {
        return baseNsIri;
   }


    /**
     * D92: also write each entity as RDF triples. {@code links} adds triples the JSON-LD of the
     * entity does not contain (e.g. the negotiation's link to its agreement subject).
     */
    public void useRdf(RdfProjection<T> projection, Function<T, List<String>> links) {
        this.rdf = Objects.requireNonNull(projection);
        this.rdfLinks = Objects.requireNonNull(links);
    }

    /**
     * D92: a criterion "operandLeft = value" that SPARQL can evaluate on the entity triples.
     * {@code pattern} returns a group graph pattern for the escaped value, in which ?g is the
     * entity's graph and ?e its subject.
     */
    public void pushDown(String operandLeft, Function<String, String> pattern) {
        pushDown.put(operandLeft, pattern);
    }

    public boolean rdfEnabled() {
        return rdf != null;
    }

    /** IRI of the entity's subject (its edc:unfoldedArtefact). */
    public String subjectIri(String entityId) {
        return isValidURI(entityId);
    }

    /**
     * SPARQL update operations that replace the entity's RDF graph, to append (with ";") to the
     * update that writes its meta-subject, so both run in one request and one transaction.
     */
    protected String rdfWrite(T instance, String entityIri) {
        if (rdf == null) {
            return "";
        }
        var graph = QueryBuilder.metaSubject(namedGraphIri, entityIri);
        var nt = rdf.toNTriples(instance, entityIri, id -> RdfProjection.EDC_NS + "id/" + id, rdfLinks.apply(instance));
        return " ;\nDROP SILENT GRAPH <" + graph + "> ;\nINSERT DATA { GRAPH <" + graph + "> {\n" + nt + "} }\n";
    }

    /** SPARQL update operation that removes the entity's RDF graph, to append with ";". */
    protected String rdfDelete(String entityIri) {
        return rdf == null ? "" : " ;\nDROP SILENT GRAPH <" + QueryBuilder.metaSubject(namedGraphIri, entityIri) + ">\n";
    }

    /** Methods: From <T> to JsonLD1.1 **/

    /**
     * Writes and reads the entity JSON with this mapper instead of the TypeManager's. Used by the
     * transfer process store, whose entity hides fields from the default mapper (FN-20).
     */
    public void useJsonMapper(ObjectMapper mapper) {
        this.jsonMapper = Objects.requireNonNull(mapper);
    }

    protected String toJson(T object){
        String json;
        try {
            json = jsonMapper != null ? jsonMapper.writeValueAsString(object) : typeManager.writeValueAsString(object);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize " + object.getClass().getSimpleName() + " to JSON", e);
        }
        return escapeStringForQuery(json);
    }

    protected T fromJson(String json, Class<T> clazz){
        if (jsonMapper == null) {
            return typeManager.readValue(json, clazz);
        }
        try {
            return jsonMapper.readValue(json, clazz);
        } catch (Exception e) {
            throw new RuntimeException("Failed to read " + clazz.getSimpleName() + " from JSON", e);
        }
    }

    /**
     * Escapes a value for a SPARQL string literal between double quotes (SPARQL 1.1 grammar,
     * STRING_LITERAL2 and ECHAR): each backslash first, one to two, so the escapes added
     * afterwards are not doubled; then the quote, and the line breaks and tab, which a literal
     * may not contain raw. A JSON value written by Jackson keeps its own escapes (\" for a quote
     * inside a string, \\ for a backslash), so after this it reads back as the same JSON.
     */
    protected String escapeStringForQuery(String value) {
        return value.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /** Validation **/

    private void validateEntityId(String entityId){
        if (entityId == null || entityId.isBlank()) {
            throw new RuntimeException("Failed using provided entity id, since it's null");
        }
    }

    /**
     * Returns the IRI for an entity id. An id that is already an absolute IRI (it has a scheme,
     * e.g. http:, https: or urn:) is returned as is; an id without ':' is prefixed with the base
     * namespace. Any other id is rejected.
     */
    protected String isValidURI(String id){
        if (isAbsoluteIri(id)) {
            return id;
        }
        if (!id.contains(":")) {
            // TODO: Fix URI, for instance encode id if its not a valid URI
            String result = baseNsIri + id;
            monitor.debug("Entity id '" + id + "' is not an IRI; using '" + result + "'");
            return result;
        }
        throw new RuntimeException("Invalid entity id '" + id + "'");
    }

    private static boolean isAbsoluteIri(String id) {
        try {
            return new URI(id).isAbsolute();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * Escapes a value so it can be placed inside a SPARQL string literal.
     * Callers add the surrounding quotes themselves (see QueryBuilderLease#updateEntityLease).
     */
    protected String sparqlString(String value) {
        if (value == null) {
            return "";
        }
        return escapeStringForQuery(value);
    }

    /**
     * Returns the IRI used as subject for an entity id: the id itself if it is already a URL,
     * otherwise the base namespace followed by the id.
     */
    protected String ensureIsIRI(String entityId) {
        return isValidURI(entityId);
    }

    /** Query methods **/

    protected void internalUpsert(String entityId, T instance){
        // DONE: Check if entityId is an IRI or rely on the base namespace
        validateEntityId(entityId);
        String entityIri = isValidURI(entityId);
        String rawJsonLd11 = toJson(instance);
        monitor.info("AbstractSparqlStore (internalUpsert): update graph <"+this.namedGraphIri+"> subject : <"+entityIri+">");
        // TODO: INSERT VALIDATION HERE
        String query = queryBuilder.buildUpdateQuery(namedGraphIri, entityIri, rawJsonLd11) + rdfWrite(instance, entityIri);
        monitor.info("SparqlStore (internalUpsert:"+queryBuilder.getStoreEntity()+"): " + query);
        sparqlClient.sparqlUpdate(query);
    }


    protected T internalFindById(String entityId, Class<T> clazz){
        // TODO: Check if entityId is an IRI or rely on the base namespace
        validateEntityId(entityId);
        String entityIri = isValidURI(entityId);
        monitor.info("AbstractSparqlStore (internalFindById): query graph <"+this.namedGraphIri+"> subject : <"+entityIri+">");
        String query = queryBuilder.findById(this.namedGraphIri, entityIri);
        String json = sparqlClient.sparqlSelect(query);
        String bindindedValue = SparqlResultsJson.firstBindingValue(json, "json");

        // TODO: Wrap in try/catch?
        if (!Objects.isNull(bindindedValue))
            return fromJson(bindindedValue, clazz);

        return null;
    }
    
    protected boolean internalAskIfExistsById(String entityId){
        validateEntityId(entityId);
        String entityIri = isValidURI(entityId);
        monitor.info("AbstractSparqlStore (internalAskIfExistsById): query graph <"+this.namedGraphIri+"> subject : <"+entityIri+">");
        String query = queryBuilder.findByIdASK(this.namedGraphIri, entityIri);
        String queryResult = sparqlClient.sparqlSelect(query);
        this.monitor.info("[TOREMOVE] AbstractSparqlStore (quickExists): bindedValue"+queryResult);
        return queryResult.contains("true");
    }

    /**
     * Applies the whole query spec (filter, sort, offset, limit) in Java, as EDC's in-memory stores
     * do (FN-2): the entities are stored only as JSON literals, so SPARQL cannot filter on their
     * properties. A filter with "id = X" reads only that entity; any other filter reads every entity
     * of the graph.
     */
    protected Stream<T> internalFindAll(QuerySpec querySpecification, Class<T> clazz){
        var spec = querySpecification != null ? querySpecification : QuerySpec.none();
        var pushed = pushedQuery(spec);
        if (pushed != null) {
            return SparqlResultsJson.allBindingValues(sparqlClient.sparqlSelect(pushed), "json").stream()
                    .map(json -> fromJson(json, clazz));
        }
        return applyQuery(candidates(spec, clazz), spec, clazz);
    }

    /**
     * D92: the whole query spec as one SPARQL query, or null when it cannot be: RDF off, a sort
     * field, a lookup by id (already a single read), or a criterion not in {@link #pushDown}.
     * Without a sort field the order is the triplestore's, as a SQL query without ORDER BY.
     */
    private String pushedQuery(QuerySpec spec) {
        if (rdf == null || spec.getSortField() != null || idCriterion(spec).isPresent()) {
            return null;
        }
        var where = new StringBuilder();
        for (var c : spec.getFilterExpression()) {
            var pattern = pushDown.get(String.valueOf(c.getOperandLeft()));
            if (pattern == null || !"=".equals(c.getOperator()) || !(c.getOperandRight() instanceof String value)) {
                return null;
            }
            where.append(pattern.apply(escapeStringForQuery(value))).append('\n');
        }
        return "PREFIX edc: <" + RdfProjection.EDC_NS + ">\nSELECT ?json WHERE {\n" + where
                + "  GRAPH <" + namedGraphIri + "> { ?g edc:json11Serialization ?json ; edc:unfoldedArtefact ?e . }\n"
                + "} OFFSET " + spec.getOffset() + " LIMIT " + spec.getLimit();
    }

    /** Filters, sorts and pages the candidates; stores with their own rules (assets) override it. */
    protected Stream<T> applyQuery(Stream<T> candidates, QuerySpec spec, Class<T> clazz) {
        return new ReflectionBasedQueryResolver<>(clazz, CRITERION_OPERATORS).query(candidates, spec);
    }

    private Stream<T> candidates(QuerySpec spec, Class<T> clazz) {
        var id = idCriterion(spec);
        if (id.isPresent()) {
            T entity;
            try {
                entity = internalFindById(id.get(), clazz);
            } catch (RuntimeException e) {
                // An id that cannot be an entity id (isValidURI rejects it) matches nothing.
                return Stream.empty();
            }
            return Stream.ofNullable(entity);
        }
        monitor.debug("AbstractSparqlStore (internalFindAll): query graph <"+this.namedGraphIri+">");
        String query = queryBuilder.findAllJsonLd(this.namedGraphIri, null, null);
        String jsonResults = sparqlClient.sparqlSelect(query);

        return SparqlResultsJson.allBindingValues(jsonResults, "json")
                .stream()
                .map(entityJsonSerialization -> {
                    try {
                        return fromJson(entityJsonSerialization, clazz);
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to deserialize "+clazz.getSimpleName()+" JSON from triplestore", e);
                    }
                });
    }

    private static Optional<String> idCriterion(QuerySpec spec) {
        return spec.getFilterExpression().stream()
                .filter(c -> "=".equals(c.getOperator()))
                .filter(c -> ID_PROPERTIES.contains(String.valueOf(c.getOperandLeft())))
                .map(Criterion::getOperandRight)
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .findFirst();
    }

    private static CriterionOperatorRegistry criterionOperators() {
        var registry = CriterionOperatorRegistryImpl.ofDefaults();
        registry.registerPropertyLookup(new AssetPropertyLookup());
        return registry;
    }


    protected void internalDelete(String entityId){
        validateEntityId(entityId);
        String entityIri = isValidURI(entityId);
        monitor.info("AbstractSparqlStore (internalDelete): query graph <"+this.namedGraphIri+"> subject : <"+entityIri+">");

        var update = queryBuilder.deleteById(namedGraphIri, entityIri) + rdfDelete(entityIri);
        monitor.info("QUERY (delete): " + update);

        sparqlClient.sparqlUpdate(update);
    }
}
