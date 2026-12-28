#!/bin/bash
set -e

source "buildScript/init/env.sh"
ENV_NB4A=1
source "buildScript/lib/core/get_source_env.sh"
pushd ..

####

if [ ! -d "sing-box" ]; then
  # clone into explicit directory "sing-box" regardless of remote repo name
  git clone --no-checkout "${SING_BOX_REPO:-https://github.com/starifly/sing-box.git}" sing-box
fi
pushd sing-box
git checkout "$COMMIT_SING_BOX"
popd

####

if [ ! -d "libneko" ]; then
  git clone --no-checkout "${LIBNEKO_REPO:-https://github.com/starifly/libneko.git}"
fi
pushd libneko
git checkout "$COMMIT_LIBNEKO"
popd

####

popd
