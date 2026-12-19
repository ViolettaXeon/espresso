#!/usr/bin/env bash
set -euo pipefail
# Only published APKs advance the counter. Never reuse an installed code.
last=$(gh api "repos/$GITHUB_REPOSITORY/releases?per_page=100" --jq '
  [.[] | select(.draft == false) | .tag_name as $tag |
   select($tag | test("^midnightly-[0-9]+$")) |
   select(any(.assets[]; .name == ("Espresso-" + $tag + "-android.apk"))) |
   $tag | split("-")[1] | tonumber] | max')
[[ "$last" =~ ^[0-9]+$ && "$last" -ge 158 ]]
echo "number=$((last + 1))" >> "$GITHUB_OUTPUT"
echo "display=1.$((last + 1 - 131))" >> "$GITHUB_OUTPUT"
