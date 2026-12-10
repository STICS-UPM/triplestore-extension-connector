package org.eclipse.edc.extension.transfer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.edc.connector.controlplane.transfer.spi.store.TransferProcessStore;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcess;
import org.eclipse.edc.extension.common.lease.SparqlLeaseManager;
import org.eclipse.edc.extension.common.lease.SparqlStoreLease;
import org.eclipse.edc.spi.query.Criterion;
import org.eclipse.edc.spi.query.QuerySpec;
import org.eclipse.edc.spi.result.StoreResult;
import org.eclipse.edc.spi.types.TypeManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static org.eclipse.edc.spi.result.StoreResult.*;

public class SparqlTransferProcessStore implements TransferProcessStore {

    /** Index field holding the correlation id on the meta-subject (FN-13). */
    private static final String CORRELATION_ID = "correlationId";

    private final SparqlStoreLease<TransferProcess> transferStore;
    private final SparqlLeaseManager leaseManager;
    private final ObjectMapper mapper;
    private final Clock clock;

    private final String leaseOwner;
    private final String leaseGraphIri;
    private final String leaseBaseIri;
    private final Duration leaseDuration;

    public SparqlTransferProcessStore(SparqlStoreLease<TransferProcess> transferStore,
                                      SparqlLeaseManager leaseManager,
                                      TypeManager typeManager,
                                      Clock clock,
                                      String leaseGraphIri,
                                      String leaseBaseIri,
                                      Duration leaseDuration,
                                      String leaseOwner) {
        this.transferStore = Objects.requireNonNull(transferStore);
        this.leaseManager = Objects.requireNonNull(leaseManager);
        // FN-20: write and read the JSON with the fields EDC hides from the default mapper,
        // in this store and in the generic reads of the lease store it wraps.
        this.mapper = TransferProcessJsonMixin.mapper(Objects.requireNonNull(typeManager));
        transferStore.useJsonMapper(mapper);
        this.clock = Objects.requireNonNull(clock);
        this.leaseGraphIri = Objects.requireNonNull(leaseGraphIri);
        this.leaseBaseIri = Objects.requireNonNull(leaseBaseIri);
        this.leaseDuration = Objects.requireNonNull(leaseDuration);
        this.leaseOwner = Objects.requireNonNull(leaseOwner);
    }

    @Override
    public StoreResult<Void> save(TransferProcess entity) {
        try {
            var json = mapper.writeValueAsString(entity);

            // TransferProcess in some versions may have participantContextId; in others it doesn’t.
            // Your SparqlStoreLease requires it, so store empty when not available.
            transferStore.internalUpsertLease(
                    entity.getId(),
                    json,
                    entity.getState(),
                    entity.getStateTimestamp(),
                    "",
                    indexFields(entity),
                    entity
            );

            // SQL stores typically break lease after persisting processed state
            leaseManager.breakLease(leaseGraphIri, transferStore.entityIri(entity.getId()), null);
            return StoreResult.success();
        } catch (Exception e) {
            //throw new RuntimeException("Failed saving TransferProcess: " + e.getMessage(), e);
            return StoreResult.generalError("Failed saving TransferProcess: " + e.getMessage());
        }
    }

    @Override
    public @Nullable TransferProcess findById(String id) {
        return transferStore.findById(id, TransferProcess.class);
    }

    @Override
    public StoreResult<TransferProcess> findByIdAndLease(String id) {
        if (id == null || id.isBlank()) {
            return generalError("TransferProcess id must not be null/blank");
        }

        if (!transferStore.existsById(id)) {
            return notFound("TransferProcess not found: " + id);
        }

        var ok = leaseManager.acquireForEntity(leaseGraphIri, transferStore.entityIri(id), leaseOwner(), leaseDuration);
        if (!ok) {
            return generalError("Entity is currently leased: " + id);
        }

        var entity = findById(id);
        if (entity == null) {
            leaseManager.breakLease(leaseGraphIri, transferStore.entityIri(id), null);
            return notFound("TransferProcess not found: " + id);
        }

        return success(entity);
    }

    @Override
    public @NotNull List<TransferProcess> nextNotLeased(int max, Criterion... criteria) {
        var states = extractStates(criteria);
        if (states.length == 0) {
            return List.of();
        }

        Stream<String> leasedIds = Stream.empty();
        var matchFields = SparqlLeaseManager.indexedCriteria(criteria);
        for (var s : states) {
            var idsForState = leaseManager.acquireByState(
                    leaseGraphIri,
                    String.valueOf(s),  // stored as edc:state "N" (FN-8)
                    matchFields,
                    max,
                    leaseOwner(),
                    leaseDuration
            ).stream();
            leasedIds = Stream.concat(leasedIds, idsForState);
        }

        return leasedIds
                .distinct()
                .map(this::findById)
                .filter(Objects::nonNull)
                .toList();
    }

    // If your TransferProcessStore SPI provides query(QuerySpec), keep this.
    // If it doesn’t exist in your version, remove it.
    public @NotNull Stream<TransferProcess> query(QuerySpec querySpec) {
        return transferStore.findAll(querySpec, TransferProcess.class);
    }

    // If your SPI has releaseLease(entityId), keep this.
    public void releaseLease(String entityId) {
        if (entityId != null && !entityId.isBlank()) {
            leaseManager.breakLease(leaseGraphIri, transferStore.entityIri(entityId), null);
        }
    }


    private String leaseOwner() {
        return (leaseOwner != null && !leaseOwner.isBlank()) ? leaseOwner : "edc-runtime";
    }

    /**
     * Index fields on the meta-subject: type and pending, which EDC passes to nextNotLeased (FN-8),
     * and the correlation id, which findForCorrelationId looks up (FN-13).
     */
    private static Map<String, String> indexFields(TransferProcess entity) {
        var fields = new HashMap<String, String>();
        fields.put("type", entity.getType().name());
        fields.put("pending", String.valueOf(entity.isPending()));
        if (entity.getCorrelationId() != null && !entity.getCorrelationId().isBlank()) {
            fields.put(CORRELATION_ID, entity.getCorrelationId());
        }
        return fields;
    }

    private static int[] extractStates(Criterion... criteria) {
        if (criteria == null || criteria.length == 0) {
            return new int[0];
        }

        return Stream.of(criteria)
                .filter(Objects::nonNull)
                .filter(c -> "state".equalsIgnoreCase((String) c.getOperandLeft()))
                .map(Criterion::getOperandRight)
                .filter(Objects::nonNull)
                .mapToInt(v -> {
                    if (v instanceof Number n) {
                        return n.intValue();
                    }
                    return Integer.parseInt(String.valueOf(v));
                })
                .distinct()
                .toArray();
    }


    // TODO: Implement these methods

    // -------------------- TransferProcessStore extra methods --------------------

    @Override
    public @Nullable TransferProcess findForCorrelationId(String correlationId) {
        if (correlationId == null || correlationId.isBlank()) {
            return null;
        }

        // FN-13: save indexes edc:correlationId on the meta-subject, next to the JSON.
        var query =
                "PREFIX edc: <https://w3id.org/edc/v0.0.1/ns/>\n" +
                        "SELECT ?j WHERE {\n" +
                        "  GRAPH <" + transferStore.graphIri() + "> {\n" +
                        "    ?s edc:" + CORRELATION_ID + " \"" + transferStore.escapeLiteral(correlationId) + "\" ;\n" +
                        "       edc:json11Serialization ?j .\n" +
                        "  }\n" +
                        "}\n" +
                        "LIMIT 1";

        var json = transferStore.selectSingleLiteral(query, "j");
        if (json == null) {
            return null;
        }

        try {
            return mapper.readValue(json, TransferProcess.class);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public StoreResult<Void> delete(String processId) {
        if (processId == null || processId.isBlank()) {
            return StoreResult.notFound("TransferProcess id must not be null or blank");
        }
        transferStore.deleteByIdInternal(processId);
        leaseManager.breakLease(leaseGraphIri, transferStore.entityIri(processId), null);
        return StoreResult.success();
    }

    @Override
    public Stream<TransferProcess> findAll(QuerySpec querySpec) {
        return transferStore.findAll(querySpec, TransferProcess.class);
    }

}