#!/bin/bash
set -euo pipefail

user=$(id -nu 1000)

export OMARCHY_INSTALL_USER="$user"
export OMARCHY_FIRST_INSTALL=1
export OMARCHY_UPGRADE=0
export OMARCHY_PATH=/usr/share/omarchy
export OMARCHY_INSTALL="$OMARCHY_PATH/install"
export OMARCHY_INSTALL_LOG_FILE=/var/log/omarchy-install.log
export PATH="$OMARCHY_PATH/bin:$PATH"
export SYSTEMD_OFFLINE=1

source "$OMARCHY_INSTALL/helpers/logging.sh"
eval "omarchy_run_leaf() $(declare -f run_logged | tail -n +2)"
run_logged() {
  case $1 in
    "$OMARCHY_INSTALL/config/snapper.sh") omarchy_log_line "Skipped: $1 (snapshots need a btrfs root)" ;;
    "$OMARCHY_INSTALL/config/firewall.sh") omarchy_log_line "Skipped: $1 (Android gives apps no netfilter)" ;;
    *) omarchy_run_leaf "$@" ;;
  esac
}

start_install_log
source "$OMARCHY_INSTALL/config/all.sh"
omarchy-apply-hardware --install-user "$user"
source "$OMARCHY_INSTALL/login/all.sh"
source "$OMARCHY_INSTALL/post-install/all.sh"
stop_install_log
