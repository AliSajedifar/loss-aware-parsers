# ADR-0001: Tool-neutral kernel before parser binding

Status: Accepted

The first executable uses `FixtureFrontend`. Candidate parser frontends must
implement the same SPI and pass the same TCK before a production binding is
selected. Native AST nodes, bindings, and identifiers cannot enter canonical
records.

