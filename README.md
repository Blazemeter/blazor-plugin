# BlazeMeter Blazor Plugin for JMeter

Records and replays a **Blazor Server** circuit. The browser loads one HTML page, negotiates a SignalR connection, then keeps a WebSocket open and speaks the binary **blazorpack** protocol. JMeter's HTTP(S) recorder never stores that socket, so a normal HTTP script does not click, navigate, or hold the circuit.

This plugin is one jar. It does not use the WebSocket sampler, a Burp extension, or a separately copied BlazorPack jar.

## What you add in JMeter

| Element | Menu | What it does |
| --- | --- | --- |
| `bzm - Blazor Recorder` | Non-Test Elements | Local proxy. Browse the app, then it inserts samplers. |
| `bzm - Blazor Server` | Samplers | One circuit step: Connect, Navigate, Invoke, Type, or Disconnect. |

A thread owns one circuit per connection name (default `blazor`). Connect opens it. Later samplers on that thread reuse it. The thread closes it when the thread ends, or when a Disconnect sampler runs.

## Build and install

Java 17 and JMeter 5.6 or newer.

```bash
mvn package
cp target/jmeter-bzm-blazor-0.5.0.jar "$JMETER_HOME/lib/ext"
```

Restart JMeter.

## Record

1. Open **File → Templates** and choose **bzm - Blazor Recorder**. The plan has a **Blazor Users** thread group, a View Results Tree inside it, and the recorder. Press **Start**. The default listen address is `127.0.0.1:8888`.
2. Set the browser HTTP proxy to `127.0.0.1` port `8888`. Include the application host; do not bypass LAN addresses.
3. Trust `~/.jmeter/blazor-recorder/ca.crt` in the browser. The path is shown on the recorder after Start. Then open the app over **http** or **https** and use it: follow links, click, type. Connect, Navigate, Type, and Invoke samplers appear in the first thread group while you browse. A thread group named **Blazor Users** is created when the plan does not have one.
4. Press **Stop** to close the circuit and add Disconnect. Firefox's `permessage-deflate` extension is removed so the circuit messages stay readable; the page still loads either way.

Stop drops the circuit bookkeeping (handshake, `StartCircuit`, root-component batches, render acknowledgements, pings). What remains is the user-level script:

- **Connect** for the page that opened the circuit. On replay it loads that page again, negotiates, and attaches the root components from the live HTML.
- **Navigate** for each `OnLocationChanged`. On replay it tells the circuit, fetches the new document the way enhanced navigation does, and updates the root components.
- **Type** for text `input` / `change` sequences. Progressive keystrokes are buffered into **one** sampler per field (see below).
- **Invoke** for other client calls, usually `BeginInvokeDotNetFromJS` for a click or submit.
- **Disconnect** at the end of the circuit.

### Typing, buffering, and parametrization

Blazor often sends one WebSocket message per keystroke (`D`, `De`, `Dem`, `Demo`). The recorder coalesces those into a single **Type** sampler so the plan stays editable:

- Coalesce key is `eventFieldInfo.componentId` when present (some apps change `eventHandlerId` on every keystroke); otherwise `eventHandlerId`.
- Flush happens on `change`, another field, click/submit/navigate/stop, or a short idle after the last `input`.
- Put `${username}`, a CSV column, or Blaze Data into the **Value** field. JMeter resolves it before the sampler runs.
- On replay, **Type** expands the *resolved* value into progressive frames (length can differ from what was recorded). The parent sample stays one row; each frame is a **sub-result**.
- .NET 8 dispatches events to the renderer's interop object rather than a static method. The recorder stores that object id on the sampler (`BlazorSampler.dotNetObjectId`, usually `1`), and replay sends the frames the same way. Plans recorded before this keep the older call shape.
- A click, submit, or typed value that the server rejects (`JS.EndInvokeDotNet` with `false`) fails the sample with the server's message.

### Sign-in shortcuts

Plain HTTP traffic is forwarded but never becomes a sampler. The recorder only looks at the browser's top-level page loads (`Sec-Fetch-Mode: navigate`, or an HTML `Accept` without enhanced navigation) to decide where **Connect** starts. Resources, fetch/XHR calls, and enhanced navigation are ignored.

When the page that opened the circuit was reached through redirects, Connect is recorded at the first URL of that chain only if:

- every hop is a `GET` on the page's own scheme, host, and port, and
- at least one redirect response set a cookie.

A test login such as `GET /FakeLogin?additionalClaims=roles|App.Admin -> 302 Set-Cookie -> GET /` is therefore recorded as `Connect ${SERVER_1}/FakeLogin?additionalClaims=roles|App.Admin`. A plain `/ -> /home` redirect, an identity provider on another host, or a form-post callback such as `POST /signin-oidc` leaves Connect on the page itself, as before. On replay Connect follows the redirects itself and sends each cookie on the next hop, on negotiate, and on the circuit WebSocket. Cookies are kept per host.

### Logins with credentials (HTTP Cookie Manager)

A login that posts a user name and password, sends JSON, or needs an anti-forgery token belongs to JMeter's HTTP samplers, not to the Blazor recorder. Put an **HTTP Cookie Manager** in the thread group (or the test plan) and the Blazor samplers use it as their cookie store:

1. HTTP Request samplers perform the login: for example `GET /Account/Login`, extract `__RequestVerificationToken` with a Regular Expression or CSS Selector Extractor, then `POST /Account/Login` with `username=${USER}`, `password=${PASS}` from a CSV Data Set Config. Record them with the HTTP(S) Test Script Recorder or write them by hand.
2. **Blazor Connect** sends the manager's cookies with the page, negotiate, and the circuit WebSocket. The transcript lists the cookie names it found (`Cookies from the HTTP Cookie Manager: .AspNetCore.Cookies`), never their values.
3. Cookies the app sets during Connect or Navigate are written back to the manager, so later HTTP samplers (an API call, logout) share the session.

Domain, path, secure, expiry, and **Clear cookies each iteration** follow the Cookie Manager's own rules. Without a Cookie Manager, each circuit keeps its own cookies per host, as before. The HTTP(S) Test Script Recorder and the Blazor Recorder both default to port `8888`; record the login and the Blazor steps one after the other, or move one recorder to another port.

Interactive sign-in (Microsoft Entra ID with MFA, for example) cannot be replayed. The application needs a test-only sign-in: a single `GET` (recorded automatically, see above) or a login that HTTP samplers can perform.

`examples/harbor.jmx` is a hand-written plan for the Harbor app at `http://192.168.1.101:5000/`: connect, open Market, open Studio, disconnect. Add a listener if you want the transcript in the GUI; the file already includes a View Results Tree.

## Sampler fields

- **Server URL** — page Connect should load, for example `http://192.168.1.101:5000/`.
- **Connection name** — circuit key on this thread.
- **Action** — Connect, Navigate, Invoke, Type, Disconnect.
- **Location** — absolute URL or path for Navigate, such as `/market`.
- **Value**, **Event types**, **Event handler id**, **Component id** — Type only. Value is what you parametrize. Event types are typically `input`, `change`, or `input,change`.
- **Hub method** and **Arguments** — Invoke only. Arguments are a JSON array, for example `["", "", "DispatchEventAsync", 0, "[]"]`.
- **Timeout (ms)** — how long a step waits for the circuit.

The sample response is a transcript: page fetches, hub calls sent, and the server messages that came back (`JS.RenderBatch`, `JS.AttachComponent`, and so on). A `JS.Error` or a server close fails the sample. Type samples include one sub-result per expanded frame.

## Checked against Harbor

`mvn test` talks to `http://192.168.1.101:5000/` when that host answers (skip with `-Dblazor.live=false`):

- Connect, then Navigate to `/market`, `/studio`, and `/desk`, with render batches and no circuit error.
- The same steps through the JMeter sampler.
- A proxy recording of that navigation, including the JDK WebSocket client (it uses `CONNECT`) and a browser-style `GET` upgrade.

## Limits

- **HTTPS.** The recorder decrypts the tunnel with its own certificate, so the browser has to trust `~/.jmeter/blazor-recorder/ca.crt` once. Inside that tunnel it speaks HTTP/1.1, which is how an HTTP/2 site is recorded. A server that refuses HTTP/1.1 does not produce samplers. Replay still speaks HTTP/2 to the real server when the server allows it. The circuit WebSocket is opened again as HTTP/1.1 when the server rejects a WebSocket on HTTP/2. A site certificate that is not in the Java trust store, such as a local development certificate, is accepted for that replay.
- **Browser return values.** Render batches are acknowledged. JavaScript calls are completed with a null result, which is enough for the Harbor pages. A call that needs a real DOM return value is not executed in a browser.
- **Clicks and Type ids.** A recorded `BeginInvokeDotNetFromJS` / Type sampler is replayed with the recorded `eventHandlerId` / `componentId`. That works when the new circuit assigns the same ids. Navigation does not depend on those ids: Navigate rebuilds the root components from the live page.
- **.NET 8 Blazor Web.** Interactive Server still speaks `blazorpack`. Hub args may include a null assembly name (`["1", null, "DispatchEventAsync", …]`); the recorder accepts that. Static SSR pages (no `@rendermode InteractiveServer`) do not open a circuit for typing.
- **JMeter Tools.** The AI browser can record through this plugin with `proxy: "127.0.0.1:8888"` and `certificates: "ignore-all"` after Blazor Recorder **Start**. `proxy: "recorder"` only follows JMeter's HTTP ProxyControl, not this plugin. Optional MCP gaps (not required for E2E): a `proxy: "blazor"` shortcut, programmatic Start/Stop of the Blazor Recorder, and a `plugin_list` / `plugin_install` entry for `jmeter-bzm-blazor-*.jar`.
- **WebAssembly roots** are not attached. An `auto` root is attached as a server component.
- **WinSock.** Not part of this plugin. Blazor Server is HTTP plus a WebSocket. LoadRunner `lrs_*` scripts are already converted to JSR223 socket samplers by the Shift Left converter; `lrs_start_ssl` is still the gap in that converter, and it is a different protocol from Blazor.

## Layout

```
com.blazemeter.jmeter.blazor.BlazorSampler          sampler, GUI class is BlazorSamplerGui
com.blazemeter.jmeter.blazor.BlazorRecorder         recorder element, GUI class is BlazorRecorderGui
com.blazemeter.jmeter.blazor.protocol               JSON, MessagePack, blazorpack frames, HTML markers
com.blazemeter.jmeter.blazor.client.BlazorSession   one circuit; HTTP and WebSocket go through Jetty 12
com.blazemeter.jmeter.blazor.recorder               proxy and WebSocket frames
```

The jar embeds Jetty 12 for HTTP and WebSocket, so install is still one file in `lib/ext`. JMeter is `provided`. MessagePack and the SignalR length prefix are implemented here, matching the `blazorpack` protocol version the browser sends when stateful reconnect is off (`version: 1`).
