#!/bin/bash
# Builds windows-x64/j3.dll on a Mac or a Linux. It needs `zig` and `rustup-init` in PATH and touches nothing outside $1,
# an empty folder for the tools: ./build.sh /tmp/j3-launcher
set -euo pipefail
work=${1:?a folder for the tools}
here=$(cd "$(dirname "$0")" && pwd)
export RUSTUP_HOME=$work/rustup CARGO_HOME=$work/cargo CARGO_TARGET_DIR=$work/target
export CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER=$work/bin/zcc
mkdir -p "$work/bin"
printf '#!/bin/bash\nexec zig ar "$@"\n' > "$work/bin/x86_64-w64-mingw32-ar"
printf '#!/bin/bash\nexec zig dlltool "$@"\n' > "$work/bin/x86_64-w64-mingw32-dlltool"
# zig has the parts of mingw under other names than Rust asks for.
cat > "$work/bin/zcc" <<EOF
#!/bin/bash
a=()
for x in "\$@"; do case "\$x" in
  -Wl,*.def) a+=("\${x#-Wl,}");;
  -l:libpthread.a|-lmsvcrt|-lmingwex|-lmingw32|-lgcc|-nodefaultlibs|-fno-use-linker-plugin|-Wl,--disable-auto-image-base) ;;
  -lgcc_eh) a+=(-lunwind);;
  -lwindows.0.53.0) a+=("\$(ls "$work"/cargo/registry/src/*/windows_x86_64_gnu-0.53.1/lib/libwindows.0.53.0.a)");;
  *) a+=("\$x");;
esac; done
exec zig cc -target x86_64-windows-gnu "\${a[@]}"
EOF
chmod +x "$work"/bin/*
[ -d "$RUSTUP_HOME/toolchains" ] || rustup-init -y --no-modify-path --profile minimal --default-toolchain 1.88.0 --target x86_64-pc-windows-gnu
PATH=$work/bin:$(ls -d "$RUSTUP_HOME"/toolchains/*/bin):$PATH
(cd "$here/.." && cargo build --release --locked --lib --features bootstrap --target x86_64-pc-windows-gnu)
cp "$CARGO_TARGET_DIR/x86_64-pc-windows-gnu/release/xplat_launcher.dll" "$here/windows-x64/j3.dll"
