#!/bin/sh
set -eu

# Named volumes may have been created root-owned before the API ran as UID 82.
# Correct ownership in place so existing checkpoint and queued files are retained.
mkdir -p /var/lib/p1/inbound
chown -R 82:82 /var/lib/p1/inbound

exec su-exec 82:82 java -cp "app.jar:dependency/*" local.inf513.http.Application
