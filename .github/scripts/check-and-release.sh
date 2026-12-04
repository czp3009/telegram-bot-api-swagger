#!/usr/bin/env bash
set -euo pipefail

tag="v${VERSION:?API version is required}"
asset="generator/build/swagger/telegram-bot-api.json"
test -s "$asset"

published_tags=$(gh api --paginate "repos/${GITHUB_REPOSITORY:?Repository is required}/releases?per_page=100" --jq '.[].tag_name')
if grep -Fxq "$tag" <<< "$published_tags"; then
  echo "Release $tag already exists"
  exit 0
fi

gh release create "$tag" "$asset" --repo "$GITHUB_REPOSITORY" \
  --target "${GITHUB_SHA:?Commit is required}" --title "$tag" \
  --notes "Telegram Bot API Swagger specification $tag"
