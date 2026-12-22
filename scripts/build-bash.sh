#!/usr/bin/env bash
# Builds the bash the app ships for "This phone" as a device (docs/device.md): GNU bash, static
# against musl, for arm64 phones and x86_64 emulators, as app/src/main/jniLibs/<abi>/libbash.so.
# Android lets an app run programs only from its native-library folder, hence the name.
#
# It runs in a throwaway Alpine container, cross-compiling with Zig's clang. The bash tarball's
# checksum is pinned below; GNU signs it (bash-$BASH_VERSION.tar.gz.sig, Chet Ramey's key
# 7C0135FB088AAF6C66C650B9BB5869F064EA74AB), and the pin was taken after checking that signature.
# Zig's tarball is pinned to the checksum ziglang.org/download/index.json publishes.
#
# bash is GPL-3.0-or-later. Its source is the pinned tarball; the app's notices name it and link it.
set -euo pipefail

BASH_VERSION=5.2.37
BASH_SHA256=9599b22ecd1d5787ad7d3b7bf0c59f312b3396d1e281175dd1f8a4014da621ff
ZIG_VERSION=0.14.1
ZIG_SHA256=24aeeec8af16c381934a6cd7d95c807a8cb2cf7df9fa40d359aa884195c4716c

root=$(cd "$(dirname "$0")/.." && pwd)
out=${BASH_OUT:-$root/android/app/src/main/jniLibs}

docker run --rm -i --cap-drop ALL --cap-add CHOWN --cap-add DAC_OVERRIDE --cap-add FOWNER --cap-add SETUID --cap-add SETGID \
  --security-opt no-new-privileges -v "$out:/out" \
  -e BASH_VERSION="$BASH_VERSION" -e BASH_SHA256="$BASH_SHA256" -e ZIG_VERSION="$ZIG_VERSION" -e ZIG_SHA256="$ZIG_SHA256" \
  -e OWNER="$(id -u):$(id -g)" \
  alpine:3.22 sh -eu <<'EOF'
apk add --no-cache build-base curl xz >/dev/null
cd /tmp
curl -sfLo zig.tar.xz "https://ziglang.org/download/$ZIG_VERSION/zig-x86_64-linux-$ZIG_VERSION.tar.xz"
echo "$ZIG_SHA256  zig.tar.xz" | sha256sum -c -
curl -sfLo bash.tar.gz "https://ftp.gnu.org/gnu/bash/bash-$BASH_VERSION.tar.gz"
echo "$BASH_SHA256  bash.tar.gz" | sha256sum -c -
tar xJf zig.tar.xz && tar xzf bash.tar.gz
zig=/tmp/zig-x86_64-linux-$ZIG_VERSION/zig
for pair in aarch64-linux-musl:arm64-v8a x86_64-linux-musl:x86_64; do
  target=${pair%%:*} abi=${pair##*:}
  rm -rf "build-$abi" && mkdir "build-$abi" && cd "build-$abi"
  # A cross build can't run configure's probes on the target: say what musl on Linux does.
  CC="$zig cc -target $target" CC_FOR_BUILD=gcc AR="$zig ar" RANLIB="$zig ranlib" \
    CFLAGS="-Os -Wno-implicit-function-declaration -Wno-int-conversion" LDFLAGS="-static -s" \
    bash_cv_func_sigsetjmp=present bash_cv_getcwd_malloc=yes bash_cv_job_control_missing=present \
    bash_cv_sys_named_pipes=present bash_cv_func_strcoll_broken=no bash_cv_printf_a_format=yes \
    bash_cv_unusable_rtsigs=no bash_cv_getenv_redef=yes bash_cv_func_ctype_nonascii=no \
    bash_cv_wcwidth_broken=no bash_cv_dev_fd=standard bash_cv_dev_stdin=present \
    ../bash-"$BASH_VERSION"/configure --host="$target" --build=x86_64-linux-musl \
      --without-bash-malloc --enable-static-link --disable-nls \
      --without-curses --disable-net-redirections >/dev/null
  make -j"$(nproc)" bash >/dev/null
  mkdir -p "/out/$abi" && cp bash "/out/$abi/libbash.so" && chown "$OWNER" "/out/$abi" "/out/$abi/libbash.so"
  cd /tmp
  echo "$abi: $(wc -c < "/out/$abi/libbash.so") bytes, sha256 $(sha256sum "/out/$abi/libbash.so" | cut -d' ' -f1)"
done
EOF
