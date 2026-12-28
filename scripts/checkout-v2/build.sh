#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
dest=$PWD/scripts/checkout-v2/.build
harness=$PWD/scripts/checkout-v2/Harness.java
if [[ -n ${REPRO_OLD:-} ]]; then
 dest=$dest/old
 rm -rf "$dest"
 mkdir -p "$dest"
 git archive fea5233a356c6552a9363e5d086fe5771d195da0 -- pom.xml 'ecommerce-*/pom.xml' \
   ecommerce-{order,payment,member,coupon,inventory,common,outbox-rocketmq}/src \
   docs/init.sql docs/sql/migrations | tar -x -C "$dest"
else
 mkdir -p "$dest"
 cp pom.xml "$dest/"
 for mod in ecommerce-*/pom.xml; do
  mkdir -p "$dest/${mod%/*}"
  cp "$mod" "$dest/$mod"
 done
 for mod in ecommerce-{common,order,member,coupon,inventory,payment,outbox-rocketmq}; do
  rm -rf "$dest/$mod/src" "$dest/$mod/target"
  cp -r "$mod/src" "$dest/$mod/"
 done
fi
cd "$dest"
mvn -o -B -ntp -pl ecommerce-order,ecommerce-member,ecommerce-coupon,ecommerce-payment -am -Dmaven.test.skip=true package >build.log || { tail -30 build.log; exit 1; }
rm -rf BOOT-INF driver
mkdir -p driver
unzip -oq ecommerce-order/target/*.jar 'BOOT-INF/lib/*'
javac -proc:none -cp 'BOOT-INF/lib/*' -d driver "$harness"
javac --release 17 -proc:none -cp "BOOT-INF/lib/*" -d . "$(dirname "$harness")/RetryProbe.java"
