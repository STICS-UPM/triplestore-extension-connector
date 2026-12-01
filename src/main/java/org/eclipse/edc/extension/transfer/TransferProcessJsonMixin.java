package org.eclipse.edc.extension.transfer;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.edc.connector.controlplane.transfer.spi.types.TransferProcess;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.spi.types.domain.DataAddress;

/**
 * Jackson mix-in that writes the TransferProcess fields whose getters carry @JsonIgnore in EDC
 * 0.15.1 (TransferProcess.java:435-486). The store keeps each entity only as JSON, so without it
 * they were lost (FN-20); the SQL store keeps them in columns (SqlTransferProcessStore.java:139-147).
 * Reading needs nothing more: the builder has a setter for each (TransferProcess.java:658-698).
 * Used only by the transfer process store; the runtime's own mapper is not changed.
 */
abstract class TransferProcessJsonMixin {

    @JsonIgnore(false) @JsonProperty("correlationId")
    abstract String getCorrelationId();

    @JsonIgnore(false) @JsonProperty("counterPartyAddress")
    abstract String getCounterPartyAddress();

    @JsonIgnore(false) @JsonProperty("transferType")
    abstract String getTransferType();

    @JsonIgnore(false) @JsonProperty("assetId")
    abstract String getAssetId();

    @JsonIgnore(false) @JsonProperty("contractId")
    abstract String getContractId();

    @JsonIgnore(false) @JsonProperty("dataDestination")
    abstract DataAddress getDataDestination();

    @JsonIgnore(false) @JsonProperty("protocol")
    abstract String getProtocol();

    /** A copy of the runtime mapper (modules and registered types included) with this mix-in. */
    static ObjectMapper mapper(TypeManager typeManager) {
        return typeManager.getMapper().copy().addMixIn(TransferProcess.class, TransferProcessJsonMixin.class);
    }
}
