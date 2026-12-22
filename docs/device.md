# This phone as Hermes' device

Hermes v1.0.8 can act on the computer a client runs on: a client declares it
(`client.capabilities {device}`, `tui_gateway/contracts/liveness.py` `UserDeviceDescriptor`), and
the `terminal`, `read_file`, `write_file`, `patch` and `search_files` tools gain `device="user"`.
Each such call crosses to that client alone as server requests
(`tui_gateway/contracts/server_requests.py`):

- `device.authorize {tool, summary, detail}`: the client grants it (`once` or for the thread) or
  denies it. With the setting on Ask each time, a sheet shows what Hermes wants to do, and Allow
  takes biometrics; with Don't ask, it is granted for the thread at once.
- `device.exec {exec_id, grant, command, login, timeout_s, stdin, cwd}`: one script run with the
  device's bash; the combined output comes back, its tail kept past 1 MiB.
- `device.cancel {exec_id}` and `device.release {grant}`.

Hermes offers the device only in local conversations (`gateway/user_device_bridge.py`
`_allows_user_device`): threads made in the app, never a messaging chat such as a Matrix Main.

## Where commands run

In the app's own storage: `files/device` is home and the starting directory, `cache/device-tmp` the
temp directory, with Android's toybox commands (`/system/bin`) on the PATH. Nothing outside the
app's sandbox is reachable, and Android stops the app's processes with it.

Hermes wraps every command in bash (its shell snapshot uses `compgen`, `shopt` and `declare -p`),
which Android doesn't have, so the app ships GNU bash 5.2, built static against musl by
`scripts/build-bash.sh` from GNU's signed tarball. Android runs programs only from an app's
native-library folder, so it ships as `jniLibs/<abi>/libbash.so`, for arm64 phones and x86_64
emulators. bash is GPL-3.0-or-later; the setting's screen (Settings, Hermes on this phone) names it and
where its source is.

## Who decides

The phone. It mints every grant and runs a script only with one it minted and still holds, so the
bridge, which carries these requests and their answers, can't add to what the phone allowed: a
grant it made up is refused. Hermes' own command approvals still apply on top, through the signed
approval endpoint as ever.

The bridge lets the app answer a server request with a result only for `device.*` requests it saw
Hermes send on that socket, and checks each answer's shape. Every other request is still only
declined over the socket; sudo and secret values still go through the signed REST endpoint.

## Phone tools

Hermes' device route offers only a shell and files, so what only the phone has (where it is) comes as
tools of the hermes-android plugin instead (`bridge/internal/hermesplugin/hermes-android/phone.py`).
Such a tool asks the plugin's "desktop half" with `ctx.request_client(session_id, name, payload)`
(Hermes v1.0.8 `hermes_cli/plugin_rpc.py`). Hermes sends the thread's viewers the server request
`plugin.request {session_id, plugin, name, payload}` one at a time, in attach order
(`gateway/session_plugin_rpc.py`); a viewer that declines (-32601) passes it to the next, and the
first answer, `{ok, value}` or `{ok: false, error}` (`PluginRequestResult`), ends it. The tool blocks
until then, the turn stops, or its timeout (180 s here, 600 s at most) passes.

The app is that desktop half (`data/PhoneTools.kt`). It answers only `plugin: "hermes-android"`
and the names it knows, and declines the rest, another plugin's included. The bridge forwards its
answer only to such a request that Hermes sent on that socket and that's still waiting, once, in
that name's shape (`bridge/internal/proxy/phonetools.go`). The answer goes only to the plugin's
tool, which reads it as data for the model: it can't answer or switch off an approval.

| Tool | Name | The phone answers |
| --- | --- | --- |
| `phone_location` | `location` | `{latitude, longitude, accuracy_m, age_s, address?}` |

Settings → Hermes on this phone → Your location: Off (refused), Ask each time (the default: a
sheet with the tool's `why`, Share after biometrics; Android's permission prompt first if the app
lacks it), or Don't ask. Only a viewer of the thread is asked, so the app must be open on it; with
none, the tool tells the model to ask the user instead. The fake gateway's `/where <why>` stands in
for the model's call in the e2e.
