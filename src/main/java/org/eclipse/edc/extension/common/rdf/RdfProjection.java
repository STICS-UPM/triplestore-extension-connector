package org.eclipse.edc.extension.common.rdf;

import jakarta.json.Json;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import org.apache.jena.graph.Graph;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.sparql.graph.GraphFactory;

import java.io.StringWriter;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Turns an entity into RDF triples: the entity is first written as JSON-LD by the same
 * transformer the EDC Management API uses for it (e.g. JsonObjectFromAssetTransformer), then
 * parsed as JSON-LD 1.1 (Jena, Titanium) and serialised as N-Triples for a SPARQL INSERT DATA.
 *
 * The transformers write expanded property IRIs but plain entity ids ("asset-1"), which are
 * relative IRIs and would be dropped by the JSON-LD to RDF algorithm. The top-level "@id" is
 * therefore replaced by the subject IRI the store uses for the entity, and any other relative
 * "@id" is resolved with the given function.
 */
public final class RdfProjection<T> {

    private static final String ID = "@id";
    private static final String CONTEXT = "@context";
    public static final String EDC_NS = "https://w3id.org/edc/v0.0.1/ns/";

    private final Function<T, JsonObject> toJsonLd;

    public RdfProjection(Function<T, JsonObject> toJsonLd) {
        this.toJsonLd = Objects.requireNonNull(toJsonLd);
    }

    /**
     * @param entity     the entity
     * @param subjectIri IRI of the entity's subject (the store's edc:unfoldedArtefact)
     * @param resolveId  IRI for a nested relative id
     * @param extra      further N-Triples lines to add (e.g. links to other entities)
     * @return N-Triples, one triple per line; blank nodes are labelled _:bN
     */
    public String toNTriples(T entity, String subjectIri, Function<String, String> resolveId, List<String> extra) {
        var jsonLd = withIris(toJsonLd.apply(entity), subjectIri, resolveId);
        Graph graph = GraphFactory.createDefaultGraph();
        RDFParser.create().fromString(jsonLd.toString()).lang(Lang.JSONLD11).parse(graph);
        var out = new StringWriter();
        RDFDataMgr.write(out, graph, Lang.NTRIPLES);
        var nt = new StringBuilder(out.toString());
        extra.forEach(line -> nt.append(line).append('\n'));
        return nt.toString();
    }

    /**
     * The JSON-LD document with absolute IRIs in every "@id" (top level: the subject IRI) and the
     * EDC namespace as vocabulary, so that keys the transformers leave as plain names (e.g. the
     * "baseUrl" of a data address) become edc: properties instead of being dropped.
     */
    static JsonObject withIris(JsonObject root, String subjectIri, Function<String, String> resolveId) {
        var b = Json.createObjectBuilder();
        if (!root.containsKey(CONTEXT)) {
            b.add(CONTEXT, Json.createObjectBuilder().add("@vocab", EDC_NS));
        }
        root.forEach((k, v) -> b.add(k, ID.equals(k) ? Json.createValue(subjectIri) : fix(v, resolveId)));
        if (!root.containsKey(ID)) {
            b.add(ID, subjectIri);
        }
        return b.build();
    }

    private static JsonValue fix(JsonValue v, Function<String, String> resolveId) {
        if (v instanceof JsonObject o) {
            var b = Json.createObjectBuilder();
            o.forEach((k, x) -> {
                if (ID.equals(k) && x instanceof JsonString s && !isAbsolute(s.getString())) {
                    b.add(k, resolveId.apply(s.getString()));
                } else {
                    b.add(k, fix(x, resolveId));
                }
            });
            return b.build();
        }
        if (v instanceof JsonArray a) {
            var b = Json.createArrayBuilder();
            a.forEach(x -> b.add(fix(x, resolveId)));
            return b.build();
        }
        return v;
    }

    private static boolean isAbsolute(String id) {
        try {
            return new URI(id).isAbsolute();
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
