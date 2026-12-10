package org.eclipse.edc.extension.common.rdf;

import jakarta.json.Json;
import jakarta.json.JsonBuilderFactory;
import jakarta.json.JsonObject;
import org.eclipse.edc.api.transformer.JsonObjectFromCallbackAddressTransformer;
import org.eclipse.edc.connector.api.management.configuration.transform.JsonObjectFromContractAgreementTransformer;
import org.eclipse.edc.connector.controlplane.api.management.contractdefinition.transform.JsonObjectFromContractDefinitionTransformer;
import org.eclipse.edc.connector.controlplane.transform.edc.contractnegotiation.from.JsonObjectFromContractNegotiationTransformer;
import org.eclipse.edc.connector.controlplane.transform.edc.from.JsonObjectFromAssetTransformer;
import org.eclipse.edc.connector.controlplane.transform.edc.policy.from.JsonObjectFromPolicyDefinitionTransformer;
import org.eclipse.edc.connector.controlplane.transform.edc.transferprocess.from.JsonObjectFromTransferProcessTransformer;
import org.eclipse.edc.connector.controlplane.transform.odrl.from.JsonObjectFromPolicyTransformer;
import org.eclipse.edc.json.JacksonTypeManager;
import org.eclipse.edc.jsonld.util.JacksonJsonLd;
import org.eclipse.edc.participant.spi.ParticipantIdMapper;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.transform.TypeTransformerRegistryImpl;
import org.eclipse.edc.transform.spi.TypeTransformerRegistry;
import org.eclipse.edc.transform.transformer.edc.from.JsonObjectFromCriterionTransformer;
import org.eclipse.edc.transform.transformer.edc.from.JsonObjectFromDataAddressTransformer;

import java.util.Map;
import java.util.function.Function;

/**
 * The JSON-LD form of each control-plane entity, written by the transformers that EDC 0.15.1
 * registers for its Management API (ManagementApiConfigurationExtension and the entity API
 * extensions): assets, policy definitions with their ODRL policy, contract definitions,
 * negotiations, agreements and transfer processes. Built once per store, independently of the
 * Management API's own registry, so the stores do not depend on the API being loaded.
 */
public final class EdcJsonLd {

    /** The type context EDC registers for JSON-LD (CoreConstants.JSON_LD, EDC 0.15.1). */
    public static final String JSON_LD = "json-ld";

    private final TypeTransformerRegistry registry;

    /**
     * @param runtimeTypeManager not used for the JSON-LD context: the transformers get their own
     *        type manager with the "json-ld" mapper of JsonLdExtension (JacksonJsonLd), so the
     *        projection does not depend on the order in which the runtime loads its extensions.
     */
    public EdcJsonLd(TypeManager runtimeTypeManager) {
        var typeManager = new JacksonTypeManager();
        typeManager.registerContext(JSON_LD, JacksonJsonLd.createObjectMapper());
        JsonBuilderFactory f = Json.createBuilderFactory(Map.of());
        // Participant ids are kept as they are (the API maps them with the DSP namespace).
        ParticipantIdMapper ids = new ParticipantIdMapper() {
            @Override
            public String toIri(String id) {
                return id;
            }

            @Override
            public String fromIri(String iri) {
                return iri;
            }
        };
        var r = new TypeTransformerRegistryImpl();
        r.register(new JsonObjectFromAssetTransformer(f, typeManager, JSON_LD));
        r.register(new JsonObjectFromDataAddressTransformer(f, typeManager, JSON_LD));
        r.register(new JsonObjectFromPolicyDefinitionTransformer(f, typeManager, JSON_LD));
        r.register(new JsonObjectFromPolicyTransformer(f, ids));
        r.register(new JsonObjectFromContractDefinitionTransformer(f, typeManager, JSON_LD));
        r.register(new JsonObjectFromCriterionTransformer(f, typeManager, JSON_LD));
        r.register(new JsonObjectFromContractNegotiationTransformer(f));
        r.register(new JsonObjectFromContractAgreementTransformer(f));
        r.register(new JsonObjectFromTransferProcessTransformer(f));
        r.register(new JsonObjectFromCallbackAddressTransformer(f));
        this.registry = r;
    }

    /** The JSON-LD of an entity, as the Management API would return it before compaction. */
    public <T> Function<T, JsonObject> writer() {
        return entity -> registry.transform(entity, JsonObject.class)
                .orElseThrow(failure -> new IllegalStateException(
                        "No JSON-LD for " + entity.getClass().getSimpleName() + ": " + failure.getFailureDetail()));
    }

    public <T> RdfProjection<T> projection() {
        return new RdfProjection<>(writer());
    }
}
