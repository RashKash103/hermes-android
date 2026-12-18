# Vendored Hermes Agent contract files

Copied unmodified from [NousResearch/hermes-agent](https://github.com/NousResearch/hermes-agent)
at tag `v1.0.7` (commit `364f6582`), under the MIT license in [LICENSE](LICENSE).

| File | Upstream path | Used by |
| --- | --- | --- |
| `gateway-contract.openrpc.json` | `apps/shared/src/gateway-contract.openrpc.json` | Bridge tests check that the fake gateway's frames and the methods the app calls exist in the contract |
| `control-socket.vectors.json` | `apps/shared/src/node/control-socket.vectors.json` | Bridge tests for the control-socket ticket client and the fake gateway's control socket |

When the deployed Hermes version changes, re-copy both files from the new tag and update the
version above. `go test ./...` in `bridge/` fails if a method or event the bridge or app depends
on disappears.
