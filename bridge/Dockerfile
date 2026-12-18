# syntax=docker/dockerfile:1
FROM --platform=$BUILDPLATFORM golang:1.27.5-trixie AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY . .
ARG TARGETOS TARGETARCH VERSION=dev
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH \
    go build -trimpath -ldflags "-s -w -X main.version=${VERSION}" -o /out/hermes-android-bridge ./cmd/hermes-android-bridge

# The pod runs the bridge as the Hermes UID (10000) so it may use the gateway's
# control socket; the image's own nonroot user is only a safe default.
FROM gcr.io/distroless/static-debian13:nonroot
COPY --from=build /out/hermes-android-bridge /usr/local/bin/hermes-android-bridge
EXPOSE 8080
ENTRYPOINT ["/usr/local/bin/hermes-android-bridge"]
CMD ["serve"]
