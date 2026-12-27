#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")/../.."
dest=$PWD/scripts/checkout-v2/.build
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
cd "$dest"
mvn -o -B -ntp -pl ecommerce-order,ecommerce-member,ecommerce-coupon -am -Dmaven.test.skip=true package >build.log || { tail -30 build.log; exit 1; }
rm -rf BOOT-INF driver
mkdir -p driver
unzip -oq ecommerce-order/target/*.jar 'BOOT-INF/lib/*'
javac -cp 'BOOT-INF/lib/*' -d driver ../Harness.java
