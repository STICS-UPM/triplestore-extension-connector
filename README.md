# TriplEDC

Persistence extension for Eclipse Dataspace Components (EDC) 0.15.1 connectors that stores
the control-plane state through a SPARQL 1.1 endpoint. Licensed under the Apache License 2.0.

## Storage layout

### Named graphs and meta-subjects (both layouts)
Each entity type is stored in its own named graph, configured per store
(e.g. `edc.triplestore.assets.index.graph.iri`).

The IRI of an entity is derived from its EDC identifier:
- an absolute IRI (e.g. `http:`, `https:`, `urn:`) is used as is;
- an identifier without `:` is prefixed with the store's base IRI;
- any other identifier is rejected.

In the graph of its type, an entity is represented by a *meta-subject* whose IRI is
`<graph IRI>:<entity IRI>`. It always has three triples:
- `rdf:type` with the entity type (e.g. `edc:Asset`);
- `edc:unfoldedArtefact`, linking to the entity IRI;
- `edc:json11Serialization`, the JSON that EDC's Jackson type manager writes for the
  Java object. Every read restores the object from this literal, without transformation.

For contract negotiations and transfer processes the meta-subject also carries the
identifier, state, state timestamp and lease triples that the state machines select on.

### Entity triples (RDF layout, `edc.triplestore.rdf.enabled=true`)
On every write:
1. The entity is converted to JSON-LD by the transformers of EDC's Management API, so
   policies are expressed in ODRL.
2. Every `@id` is made absolute with the same rule as above. If the document has no
   `@context`, the EDC namespace (`https://w3id.org/edc/v0.0.1/ns/`) is set as `@vocab`,
   so keys left as plain names (e.g. `baseUrl` of a data address) become `edc:`
   properties instead of being dropped.
3. The document is parsed as JSON-LD 1.1 with Apache Jena and written as N-Triples into
   a named graph named after the meta-subject.
4. That graph is replaced (`DROP SILENT GRAPH`, `INSERT DATA`) in the same SPARQL Update
   request that writes the meta-subject, so both change in one write transaction on
   Fuseki/TDB2. A delete removes both.

A contract negotiation also links to its agreement (`edc:contractAgreement`), so a query
can join negotiations with the terms of their agreements.

The stores use the entity triples in query patterns only; entities are always read back
from the JSON literal. Triples changed outside the connector are therefore not seen by it.

## Stores
TriplEDC registers SPARQL-based stores for: assets, policy definitions, contract
definitions, contract negotiations and agreements, transfer processes, endpoint data
reference cache and entry index, data plane instances, participant contexts and their
configuration, and participant identity resolution
(`src/main/resources/META-INF/services`).

## Queries
- Read by identifier: one `SELECT` of the JSON literal of a meta-subject, in both layouts.
- Create and update: an `ASK` for the meta-subject, then one SPARQL Update.
- Other queries, JSON layout: every JSON literal of the type's graph is read, deserialized,
  and filtered, sorted and paged in Java with EDC's `ReflectionBasedQueryResolver`.
- Other queries, RDF layout (`edc.triplestore.rdf.enabled=true`; off by default): a query
  becomes one SPARQL `SELECT` with `OFFSET` and `LIMIT` when it has no sort field and each
  of its criteria is an equality on one of these fields:
  - contract definitions: `accessPolicyId`, `contractPolicyId` (EDC checks them before
    deleting a policy definition);
  - contract negotiations: `contractAgreement.assetId` (checked before deleting an asset)
    and `contractAgreement.id` (lookup of an agreement's negotiation).
  A query without criteria (plain paging) only reads the meta-subjects of the type's graph.
  Every other query keeps the Java evaluation.
- Without a sort field, results come in the triplestore's order, as an SQL query without
  `ORDER BY`.

## Configuration
Required: `edc.triplestore.sparql.query.endpoint`, `edc.triplestore.sparql.update.endpoint`.

| Setting | Default |
|---|---|
| `edc.triplestore.auth.username`, `edc.triplestore.auth.password` | none (no HTTP authentication) |
| `edc.triplestore.rdf.enabled` | `false` (JSON layout) |
| `edc.triplestore.lease.owner` | `edc-runtime` |
| `edc.triplestore.lease.duration` (ISO-8601) | `PT60S` |
| `edc.triplestore.lease.base.iri` | `urn:edc:ns:lease:` (negotiations), `urn:edc:lease:` (transfers) |

Named graph (`<prefix>.index.graph.iri`) and entity base IRI (`<prefix>.graph.base.iri`) per store:

| Store | Prefix | Default graph | Default base IRI |
|---|---|---|---|
| Assets | `edc.triplestore.assets` | `urn:edc:index:assets` | `urn:edc:asset:` |
| Policy definitions | `edc.triplestore.policy` | `urn:edc:graph:policies` | `urn:edc:policy:` |
| Contract definitions | `edc.triplestore.contractdefinitions` | `urn:edc:graph:contractdefinitions` | `urn:edc:contractdefinition:` |
| Contract negotiations | `edc.triplestore.contract.negotiation` | `urn:edc:graph:contractnegotiations` | `urn:edc:contractnegotiation:` |
| Contract agreements | `edc.triplestore.contract.agreement` | `urn:edc:graph:contractagreements` | `urn:edc:ns:contractagreement:` |
| Transfer processes | `edc.triplestore.transfer` | `urn:edc:graph:transferprocesses` | `urn:edc:transferprocess:` |

The other stores (EDR cache and entry index, data plane instances, participant contexts and
identity) follow the same pattern; see their `*Extension.java` for the exact keys and defaults.

## Versions
- `v0.1.0`: JSON layout, the version measured as Triplestore in the benchmark
  ([STICS-UPM/edc-persistence-experiments](https://github.com/STICS-UPM/edc-persistence-experiments)).
- `v0.2.0`: adds the RDF layout (`edc.triplestore.rdf.enabled`), the version measured as
  Triplestore (RDF).
- `v0.2.1`: the contract definition store reads its base IRI from
  `edc.triplestore.contractdefinitions.graph.base.iri` (it used the assets key) and its default
  graph is `urn:edc:graph:contractdefinitions`. Contract definitions stored with an earlier
  default graph are not seen after upgrading unless
  `edc.triplestore.contractdefinitions.index.graph.iri` is set to that graph. The benchmark
  sets this graph explicitly, so its results are unchanged; v0.2.1 passes the benchmark's
  41-step functional check.
- `v0.2.2`: same code as v0.2.1, with Zenodo and citation metadata.
- `v0.2.3`: same code as v0.2.1; the citation metadata list the four authors. This is the version
  archived on Zenodo (DOI [10.5281/zenodo.25341509](https://doi.org/10.5281/zenodo.25341509)).
