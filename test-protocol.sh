#!/bin/sh
set -eu
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
javac -d "$classes" app/src/main/java/cz/pitriss/qcysrv/QcyProtocol.java app/src/main/java/cz/pitriss/qcysrv/QcyEqCopy.java app/src/main/java/cz/pitriss/qcysrv/QcyEqTune.java app/src/main/java/cz/pitriss/qcysrv/QcyEqEdit.java app/src/main/java/cz/pitriss/qcysrv/QcyEq87to59.java app/src/main/java/cz/pitriss/qcysrv/QcyEqChannelProbe.java app/src/main/java/cz/pitriss/qcysrv/QcyEqTelemetry.java app/src/main/java/cz/pitriss/qcysrv/QcyAncText.java app/src/main/java/cz/pitriss/qcysrv/QcyHumanStatus.java app/src/main/java/cz/pitriss/qcysrv/QcyDeviceIdentity.java tests/ProtocolSelfTest.java tests/EqChannelProbeSelfTest.java tests/EqCopySelfTest.java tests/EqTuneSelfTest.java tests/EqEditSelfTest.java tests/Eq87To59SelfTest.java tests/EqTelemetrySelfTest.java tests/AncTextSelfTest.java tests/HumanStatusSelfTest.java tests/DeviceIdentitySelfTest.java
java -cp "$classes" ProtocolSelfTest
java -cp "$classes" EqChannelProbeSelfTest
java -cp "$classes" EqCopySelfTest
java -cp "$classes" cz.pitriss.qcysrv.EqTuneSelfTest "$classes"
java -cp "$classes" cz.pitriss.qcysrv.EqEditSelfTest "$classes"
java -cp "$classes" Eq87To59SelfTest
java -cp "$classes" EqTelemetrySelfTest
java -cp "$classes" AncTextSelfTest
java -cp "$classes" HumanStatusSelfTest
java -cp "$classes" DeviceIdentitySelfTest
python3 ./tests/test-device-routing.py
python3 -B ./tests/test-eq-audit.py
python3 -B ./tests/test-eq-presets.py
python3 -B ./tests/test-eq-catalog.py "$classes"
