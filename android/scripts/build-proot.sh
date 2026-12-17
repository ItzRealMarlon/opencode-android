#!/usr/bin/env bash
set -euo pipefail

android_dir="$(cd "$(dirname "$0")/.." && pwd)"
ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-}/ndk/27.2.12479018}"
test -x "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang" || {
  echo "Android NDK not found. Set ANDROID_NDK_HOME." >&2
  exit 1
}

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

curl --fail --location --retry 3 \
  https://github.com/termux/proot/archive/refs/tags/v5.1.107.105.zip \
  --output "$work/proot.zip"
echo "d41ccba799f2998b19f13b89cf1bcc756cdd1f264f8d74f41fbf6bcf77990971  $work/proot.zip" | sha256sum --check
unzip -q "$work/proot.zip" -d "$work"

curl --fail --location --retry 3 \
  https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz \
  --output "$work/talloc.tar.gz"
echo "912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007  $work/talloc.tar.gz" | sha256sum --check
tar -xzf "$work/talloc.tar.gz" -C "$work"

jobs="$(nproc)"
for target in arm64-v8a x86_64; do
  case "$target" in
    arm64-v8a) triple=aarch64-linux-android ;;
    x86_64) triple=x86_64-linux-android ;;
  esac

  toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
  prefix="$work/install-$target"
  mkdir -p "$prefix/lib" "$prefix/include"
  export CC="$toolchain/${triple}26-clang"
  export AR="$toolchain/llvm-ar"
  export RANLIB="$toolchain/llvm-ranlib"
  export CFLAGS="-O2 -fPIC"

  cat > "$work/talloc-$target-answers" <<'EOF'
Checking uname sysname type: "Linux"
Checking uname machine type: "dontcare"
Checking uname release type: "dontcare"
Checking uname version type: "dontcare"
Checking simple C program: OK
building library support: OK
Checking for large file support: OK
Checking for -D_FILE_OFFSET_BITS=64: OK
Checking for WORDS_BIGENDIAN: OK
Checking for C99 vsnprintf: OK
Checking for HAVE_SECURE_MKSTEMP: OK
rpath library support: OK
-Wl,--version-script support: FAIL
Checking correct behavior of strtoll: OK
Checking correct behavior of strptime: OK
Checking for HAVE_IFACE_GETIFADDRS: OK
Checking for HAVE_IFACE_IFCONF: OK
Checking for HAVE_IFACE_IFREQ: OK
Checking getconf LFS_CFLAGS: OK
Checking for large file support without additional flags: OK
Checking for working strptime: OK
Checking for HAVE_SHARED_MMAP: OK
Checking for HAVE_MREMAP: OK
Checking for HAVE_INCOHERENT_MMAP: OK
Checking getconf large file support flags work: OK
EOF

  (
    cd "$work/talloc-2.5.0"
    ./configure \
      --prefix="$prefix" \
      --disable-rpath \
      --disable-python \
      --cross-compile \
      --cross-answers="$work/talloc-$target-answers"
    make -j"$jobs"
  )
  cp "$work/talloc-2.5.0/talloc.h" "$prefix/include/"
  "$AR" rcs "$prefix/lib/libtalloc.a" \
    "$work/talloc-2.5.0"/bin/default/talloc*.o \
    "$work/talloc-2.5.0"/bin/default/lib/replace/*.o

  source="$work/proot-5.1.107.105"
  sed -i '/#include <stdlib.h>/a #include <string.h>' "$source/src/extension/ashmem_memfd/ashmem_memfd.c"
  make -C "$source/src" clean
  make -C "$source/src" -j"$jobs" \
    CC="$CC" LD="$CC" \
    OBJCOPY="$toolchain/llvm-objcopy" \
    OBJDUMP="$toolchain/llvm-objdump" \
    STRIP="$toolchain/llvm-strip" \
    CPPFLAGS="-D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -DARG_MAX=131072 -DVERSION=\\\"5.1.107.105\\\" -I$prefix/include -I$source/src" \
    CFLAGS="-Wall -Wextra -O2" \
    LDFLAGS="-L$prefix/lib -ltalloc -Wl,-z,noexecstack"

  output="$android_dir/app/src/main/jniLibs/$target"
  mkdir -p "$output"
  "$toolchain/llvm-strip" "$source/src/proot"
  install -m 755 "$source/src/proot" "$output/libproot.so"
done
