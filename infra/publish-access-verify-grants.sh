#!/bin/sh
set -eu

registry_dir=/app/access-verify
source_grants=/app/grants-source.json
snapshot="$registry_dir/grants.json"
trap 'exit 0' TERM INT
while true; do
    if [ -s "$source_grants" ]; then
        expires=$(date -u -d "@$(( $(date -u +%s) + 120 ))" +%Y-%m-%dT%H:%M:%SZ)
        draft=$(mktemp "$registry_dir/.grants.XXXXXX")
        {
            printf '{"schemaVersion":1,"validUntil":"%s","grants":' "$expires"
            cat "$source_grants"
            printf '}\n'
        } > "$draft"
        chmod 0644 "$draft"
        mv -f "$draft" "$snapshot"
    fi
    sleep 30 &
    wait "$!"
done
