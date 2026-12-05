#!/bin/bash
cd "$(dirname "$0")/.."
pkill -f fake_adbd.py >/dev/null 2>&1
sleep 0.3
rm -rf /tmp/dshkeys; mkdir -p /tmp/dshkeys
python3 test/fake_adbd.py 15555 > /tmp/adbd.log 2>&1 &
SRV=$!
sleep 1
java -cp test/out Harness > /tmp/client.log 2>&1 &
CLI=$!
for i in $(seq 1 30); do
  kill -0 $CLI 2>/dev/null || break
  sleep 0.5
done
kill $CLI 2>/dev/null; kill $SRV 2>/dev/null
wait 2>/dev/null
echo "===== CLIENT ====="; cat /tmp/client.log
echo "===== SERVER ====="; cat /tmp/adbd.log
