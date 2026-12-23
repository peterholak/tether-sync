#!/bin/bash
# Controls a running debug build of the app ("build.sh --debug --install"), and prints its state.
# Commands: status, start-recording [name], stop-recording, update-location, show-window, show-map
set -euo pipefail
echo "${*:-status}" | /usr/bin/nc -U "$HOME/Library/Application Support/tether-sync-desktop/control.sock"
