#!/bin/sh
# Optional llama.cpp experiments only. Never replace the app's LiteRT model.
set -eu
cd "$(dirname "$0")/.."
dest=build/gguf
mkdir -p "$dest"

verify() {
    if command -v sha256sum >/dev/null; then
        printf '%s  %s\n' "$1" "$2" | sha256sum -c -
    else
        printf '%s  %s\n' "$1" "$2" | shasum -a 256 -c -
    fi
}

fetch() {
    out="$dest/$2"
    if test -f "$out"; then verify "$3" "$out"; return; fi
    curl -fL --retry 2 --proto '=https' --proto-redir '=https' \
        "https://huggingface.co/$1/$2" -o "$out.partial"
    verify "$3" "$out.partial"
    mv "$out.partial" "$out"
}

case "${1:-}" in
    andy)
        fetch corbanyax/andy-select-v2-2b-GGUF/resolve/ef52d08686d307c4c1583de6a220366a7cd2911d \
            andy-select-v2-2b-Q4_K_M.gguf afb36dcb994073a2009763c6964f4055e7db576922f7e32249170cb106a6441a
        ;;
    owl)
        repo=mradermacher/GUI-Owl-1.5-2B-Instruct-GGUF/resolve/a0592aa615540e507a918bc6281fdbfc1b441361
        fetch "$repo" GUI-Owl-1.5-2B-Instruct.Q4_K_M.gguf 5fd2c77781a14a91128928b5bd313252aab076b44682396af4bb2c99667f5ef5
        fetch "$repo" GUI-Owl-1.5-2B-Instruct.mmproj-Q8_0.gguf 16748786911f630d0c14869ac28999f77715053a62b2a00d2327021bd6d2afb7
        ;;
    sico)
        repo=Xylolabs/Sico-GUI-4B-GGUF/resolve/3f36dac1a7fda1a2c753aeea1c621ac1b18b423c
        fetch "$repo" Sico-GUI-4B-Q4_K_M.gguf 476e15afeab71de66c92bddb43c9e86244563a97095959c1749674bbcbe6bd45
        fetch "$repo" mmproj-Q8_0.gguf a4cd20cc75208100f6e2ba3f22282b9b9a007509d3d5653fcc7190fee13b0a7e
        ;;
    *) echo "Choose andy, owl or sico." >&2; exit 2 ;;
esac
