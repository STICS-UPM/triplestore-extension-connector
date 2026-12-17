package org.eclipse.edc.extension.asset;
import static org.eclipse.edc.spi.result.StoreResult.success;
import static org.eclipse.edc.spi.result.StoreResult.notFound;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.apache.jena.ext.com.google.common.base.Strings;
import org.eclipse.edc.connector.controlplane.asset.spi.domain.Asset;
import org.eclipse.edc.connector.controlplane.asset.spi.index.AssetIndex;
import org.eclipse.edc.extension.common.sparql.ISparqlClient;
import org.eclipse.edc.extension.common.store.AbstractSparqlStore;
import org.eclipse.edc.extension.common.store.StoreEntity;
import org.eclipse.edc.spi.monitor.Monitor;
import org.eclipse.edc.spi.persistence.EdcPersistenceException;
import org.eclipse.edc.spi.query.Criterion;
import org.eclipse.edc.spi.query.QuerySpec;
import org.eclipse.edc.spi.query.SortOrder;
import org.eclipse.edc.store.FieldComparator;
import org.eclipse.edc.spi.result.StoreResult;
import org.eclipse.edc.spi.types.TypeManager;
import org.eclipse.edc.spi.types.domain.DataAddress;

public class SparqlAssetIndexStore extends AbstractSparqlStore<Asset> implements AssetIndex {

    private final static String ASSET_ID_NULL_OR_BLANK = "Asset id must not be null/blank";

    public SparqlAssetIndexStore(ISparqlClient sparqlClient, TypeManager typeManager, String nameGraphIri, String baseNsIri, Monitor monitor) {
        super(sparqlClient, typeManager, nameGraphIri, baseNsIri, monitor, StoreEntity.ASSET);
    }

    @Override
    public StoreResult<Void> create(Asset asset) {
        String id = asset.getId();
        if (Strings.isNullOrEmpty(id))
            return StoreResult.generalError(ASSET_ID_NULL_OR_BLANK);

        if (internalAskIfExistsById(id))
            return StoreResult.alreadyExists(AssetIndex.ASSET_EXISTS_TEMPLATE.formatted(id));

        monitor.info("[SparqlAssetIndex] creating Asset: "+asset.toString());
        createUpdate(asset);
        return StoreResult.success();
    }

    @Override
    public StoreResult<Asset> updateAsset(Asset asset) {
        String id = asset.getId();
        if (Strings.isNullOrEmpty(id))
            return StoreResult.generalError(ASSET_ID_NULL_OR_BLANK);

        if (!internalAskIfExistsById(id))
            return StoreResult.alreadyExists(AssetIndex.ASSET_NOT_FOUND_TEMPLATE.formatted(id));

        createUpdate(asset);
        return StoreResult.success(asset);
    }

    private void createUpdate(Asset asset) {
        DataAddress dataAddress = asset.getDataAddress();
        String id = asset.getId();
        try {
            internalUpsert(id, asset);
        }catch (Exception e) {
            throw new EdcPersistenceException("Error creating/updating Asset %s".formatted(id), e);
        }
    }



    @Override
    public StoreResult<Asset> deleteById(String assetId) {
        if (Strings.isNullOrEmpty(assetId))
            return StoreResult.generalError(ASSET_ID_NULL_OR_BLANK);

        if (!internalAskIfExistsById(assetId))
            return StoreResult.alreadyExists(AssetIndex.ASSET_NOT_FOUND_TEMPLATE.formatted(assetId));
        Asset existing;
        try {
            existing = internalFindById(assetId, Asset.class);
            if (Objects.isNull(existing))
                return notFound("Asset not found: " + assetId);
            internalDelete(assetId);
        }catch(Exception e){
            throw new EdcPersistenceException("Error deleting Asset %s".formatted(assetId), e);
        }
        return success(existing);
    }

    @Override
    public Stream<Asset> queryAssets(QuerySpec querySpec) {
        return internalFindAll(querySpec, Asset.class);
    }

    @Override
    public Asset findById(String assetId) {
        return internalFindById(assetId, Asset.class);
    }

    @Override
    public DataAddress resolveForAsset(String assetId) {
        // null for an unknown asset, as EDC's InMemoryAssetIndex does (FN-21)
        Asset asset = internalFindById(assetId, Asset.class);
        return asset != null ? asset.getDataAddress() : null;
    }

    @Override
    public long countAssets(List<Criterion> list) {
        // FN-3: the provider counts selector + "id = asset" to validate an offer
        // (ContractValidationServiceImpl.java:142-146, EDC 0.15.1).
        var spec = QuerySpec.Builder.newInstance().filter(list).limit(Integer.MAX_VALUE).build();
        return internalFindAll(spec, Asset.class).count();
    }

    /**
     * Assets are filtered and sorted as InMemoryAssetIndex does (InMemoryAssetIndex.java:53-66,
     * 142-149): criteria through the operator registry, whose asset property lookup reads
     * properties and private properties; sort by a property or private property, else by field.
     */
    @Override
    protected Stream<Asset> applyQuery(Stream<Asset> candidates, QuerySpec spec, Class<Asset> clazz) {
        Predicate<Asset> predicate = spec.getFilterExpression().stream()
                .map(CRITERION_OPERATORS::<Asset>toPredicate)
                .reduce(x -> true, Predicate::and);
        Comparator<Asset> comparator = spec.getSortField() == null
                ? (a, b) -> 0
                : new PropertyComparator(spec.getSortField(), spec.getSortOrder());
        return candidates.filter(predicate).sorted(comparator).skip(spec.getOffset()).limit(spec.getLimit());
    }

    /** Same rule as EDC's AssetComparator (package-private there, AssetComparator.java:30-42). */
    private static final class PropertyComparator extends FieldComparator<Asset> {

        PropertyComparator(String sortField, SortOrder sortOrder) {
            super(sortField, sortOrder);
        }

        @Override
        @SuppressWarnings("unchecked")
        public int compare(Asset a1, Asset a2) {
            var f1 = a1.getPropertyOrPrivate(fieldName);
            var f2 = a2.getPropertyOrPrivate(fieldName);
            if (!(f1 instanceof Comparable) || !(f2 instanceof Comparable)) {
                return super.compare(a1, a2);
            }
            var c1 = (Comparable<Object>) f1;
            return sortOrder == SortOrder.ASC ? c1.compareTo(f2) : ((Comparable<Object>) f2).compareTo(f1);
        }
    }




}