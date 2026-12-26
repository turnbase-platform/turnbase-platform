#!/bin/sh
# Makes the bucket and says which page may upload to it. Safe to run again. Used by docker-compose.yml
# and by the chart, which has a copy.
set -eu
store=${OBJECT_STORE_ENDPOINT:-http://object-store:8333}
bucket=${TURNBASE_ARTIFACT_STORE_BUCKET:?}

mc alias set store "$store" "$OBJECT_STORE_ADMIN_ACCESS_KEY" "$OBJECT_STORE_ADMIN_SECRET_KEY" > /dev/null
mc mb --ignore-existing "store/$bucket"
# Browsers upload straight to the store with a signed URL, and only from the platform's own page.
mc cors set "store/$bucket" - <<XML
<CORSConfiguration>
  <CORSRule>
    <AllowedOrigin>${TURNBASE_PLATFORM_ORIGIN:?}</AllowedOrigin>
    <AllowedMethod>PUT</AllowedMethod>
    <AllowedHeader>content-type</AllowedHeader>
    <AllowedHeader>x-amz-checksum-sha256</AllowedHeader>
    <AllowedHeader>if-none-match</AllowedHeader>
    <MaxAgeSeconds>600</MaxAgeSeconds>
  </CORSRule>
</CORSConfiguration>
XML
