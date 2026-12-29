# Shared code

Used by the agent, the server and the review tool. It contains nothing that is
specific to one of them.

| Module | Content |
|---|---|
| `codec` | the recording format: records, values with object identity, content hashes |
| `renderer` | turns records into the text of `.dft` files |
| `processing` | joins the records of a run to complete calls; used by the server and by the review tool |
| `spi/session-resolver-api`, `spi/jpa-proxy-resolver-api` | the plugin interfaces, one each and without dependencies |

The format is described in
[arachna-trace-docs/spec](https://github.com/gabert/arachna-trace-docs/blob/main/spec/README.md).
A change of the format must be made in both places.

A good order to read the code: `Codec`, `EnvelopeSerializer`, `RecordType` and
`RecordWriter`, `Hasher`, `RecordRenderer`.
