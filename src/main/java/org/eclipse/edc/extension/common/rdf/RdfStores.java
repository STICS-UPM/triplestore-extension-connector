package org.eclipse.edc.extension.common.rdf;

import org.eclipse.edc.connector.controlplane.contract.spi.types.agreement.ContractAgreement;
import org.eclipse.edc.connector.controlplane.contract.spi.types.negotiation.ContractNegotiation;
import org.eclipse.edc.extension.common.store.AbstractSparqlStore;
import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.types.TypeManager;

import java.util.List;

/**
 * D92: turns on the RDF layout of each store. Off by default, so the same sources also build the
 * measured layout (JSON literal only); on with edc.triplestore.rdf.enabled=true.
 *
 * Criteria pushed to SPARQL are the ones EDC 0.15.1 uses internally on these stores
 * (constants in control-plane-aggregate-services): PolicyDefinitionServiceImpl checks contract
 * definitions by accessPolicyId and contractPolicyId before deleting a policy,
 * AssetServiceImpl checks negotiations by contractAgreement.assetId before deleting an asset,
 * and ContractAgreementServiceImpl finds the negotiation of an agreement by contractAgreement.id.
 * Every other criterion keeps the Java evaluation of the measured layout.
 */
public final class RdfStores {

    public static final String ENABLED = "edc.triplestore.rdf.enabled";

    private RdfStores() {
    }

    public static boolean enabled(Config config) {
        return config.getBoolean(ENABLED, false);
    }

    /** Assets, policy definitions, transfer processes and agreements: triples, no extra criteria. */
    public static <T> void plain(AbstractSparqlStore<T> store, TypeManager typeManager) {
        store.useRdf(new EdcJsonLd(typeManager).projection(), e -> List.of());
    }

    public static <T> void contractDefinitions(AbstractSparqlStore<T> store, TypeManager typeManager) {
        plain(store, typeManager);
        store.pushDown("accessPolicyId", v -> "  GRAPH ?g { ?e edc:accessPolicyId \"" + v + "\" . }");
        store.pushDown("contractPolicyId", v -> "  GRAPH ?g { ?e edc:contractPolicyId \"" + v + "\" . }");
    }

    /**
     * Negotiations link to the subject of their agreement (edc:contractAgreement), which the
     * agreement store writes in its own graph, so a query can join a negotiation with the
     * properties of its agreement.
     */
    public static void negotiations(AbstractSparqlStore<ContractNegotiation> negotiations,
                                    AbstractSparqlStore<ContractAgreement> agreements, TypeManager typeManager) {
        negotiations.useRdf(new EdcJsonLd(typeManager).projection(), n -> {
            var agreement = n.getContractAgreement();
            if (agreement == null || agreement.getId() == null) {
                return List.of();
            }
            return List.of("<" + negotiations.subjectIri(n.getId()) + "> <" + RdfProjection.EDC_NS
                    + "contractAgreement> <" + agreements.subjectIri(agreement.getId()) + "> .");
        });
        negotiations.pushDown("contractAgreement.id", v -> "  GRAPH ?g { ?e edc:contractAgreementId \"" + v + "\" . }");
        negotiations.pushDown("contractAgreement.assetId", v ->
                "  GRAPH ?ga { ?ag edc:assetId \"" + v + "\" . }\n  GRAPH ?g { ?e edc:contractAgreement ?ag . }");
        plain(agreements, typeManager);
    }
}
