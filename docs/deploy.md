# Deploying the bridge

The bridge must run **in the Hermes pod**, as the gateway's UID, with the Hermes data volume
mounted: the gateway answers its control socket (`$HERMES_HOME/gateway.sock`) only for a peer
with its own UID, and redeems tickets only from loopback. A separate Deployment cannot work
([spike 1](spikes/README.md)).

## Image

`ghcr.io/rashkash103/hermes-android-bridge`, built by `.github/workflows/bridge.yml` for
`linux/amd64` and `linux/arm64`, signed with keyless cosign:

```sh
cosign verify ghcr.io/rashkash103/hermes-android-bridge:<tag> \
  --certificate-identity-regexp 'https://github.com/RashKash103/hermes-android/.github/workflows/bridge.yml@.*' \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com
```

## Sidecar

Add a container next to `hermes` in the Deployment (pin the image by digest):

```yaml
- name: android-bridge
  image: ghcr.io/rashkash103/hermes-android-bridge:<version>@sha256:<digest>
  args: ["serve"]
  ports:
    - name: bridge
      containerPort: 8080
  env:
    - name: HERMES_HOME
      value: /opt/data
    - name: HERMES_BRIDGE_DB
      value: /opt/data/android-bridge/bridge.db
    - name: HERMES_BRIDGE_PUBLIC_URL
      value: https://hermes-bridge.<your-tailnet>.ts.net   # what the phone dials
    # Only if Hermes talks to more than one Matrix DM: which one is the app's Main thread.
    # - name: HERMES_BRIDGE_MAIN_KEY
    #   value: "agent:main:matrix:dm:!roomid:example.org"
    # Push (M3). Leave unset until then.
    # - name: FCM_SERVICE_ACCOUNT_FILE
    #   value: /secrets/fcm/service-account.json
    # - name: UNIFIEDPUSH_ALLOWED_HOSTS
    #   value: ntfy.example.com
  securityContext:
    allowPrivilegeEscalation: false
    readOnlyRootFilesystem: true
    capabilities:
      drop: ["ALL"]
  readinessProbe:
    httpGet: { path: /healthz, port: bridge }
  livenessProbe:
    httpGet: { path: /healthz, port: bridge }
    periodSeconds: 30
  resources:
    requests: { cpu: 10m, memory: 32Mi }
    limits: { memory: 128Mi }
  volumeMounts:
    - name: data
      mountPath: /opt/data
```

The pod-level `runAsUser: 10000` applies to the sidecar too, which is what the control socket
requires. To find the Main thread the bridge reads Hermes' session routing (`state.db`, falling
back to `sessions/sessions.json`) read-only; it never writes to Hermes' files. The bridge's database (device public keys, push targets, the audit log) lives on the
same volume; anything running as that UID can already reach the gateway, so this adds no new
exposure.

`/healthz` reports `"gateway": "connected"` once the gateway is up. At start the bridge waits up
to five minutes for a compatible gateway and exits if the gateway's protocol is one it does not
understand.

## Network

- Expose port 8080 only through the VPN (for example a Tailscale operator Service) or an
  ingress that requires client certificates. Never publicly.
- With a default-deny NetworkPolicy, allow ingress to port 8080 from the VPN or ingress pods
  only. The bridge needs egress only for push (M3): HTTPS to `fcm.googleapis.com` and
  `oauth2.googleapis.com`, or to your UnifiedPush server.
- Keep `API_SERVER_ENABLED=false` on Hermes; the bridge does not use the HTTP API server.

## Pairing a phone

```sh
kubectl -n hermes exec -it deploy/hermes -c android-bridge -- hermes-android-bridge pair
```

This prints a QR code and a code valid for five minutes, once. Scan it in the app, or with the
system camera. Other commands: `devices`, `revoke <device-id>`, `audit`, `version`.

## Hermes configuration

For scheduled job output to appear in the Main thread, set `cron.mirror_delivery: true` in the
Hermes config ([spike 8](spikes/README.md#required-hermes-config-change)).
