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
