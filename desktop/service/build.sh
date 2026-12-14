#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p "$1"
out="$(cd "$1" && pwd)"
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
mkdir -p "$stage/src/main/java/io/lingua/embedded"
cp -R backend/src/main/ "$stage/src/main/"
cp desktop/service/src/*.java "$stage/src/main/java/io/lingua/embedded/"
sed 's|<java.version>|<start-class>io.lingua.embedded.Desktop</start-class><java.version>|' backend/pom.xml > "$stage/pom.xml"
shift
mvn "$@" -f "$stage/pom.xml" -Pdesktop -DskipTests -ntp package
cp "$stage/target/workspace-0.1.0.jar" "$out/service.jar"
unzip -p "$out/service.jar" 'BOOT-INF/lib/h2-*.jar' > "$stage/h2.jar"
python3 desktop/service/schema.py > "$stage/schema.sql"
python3 desktop/service/seed.py >> "$stage/schema.sql"
java -Xmx700m -cp "$stage/h2.jar" org.h2.tools.RunScript -url "jdbc:h2:$stage/seed;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,KEY,DAY,MONTH,YEAR,USER,ROLE,POSITION" -script "$stage/schema.sql"
cp "$stage/seed.mv.db" "$out/"
cp frontend/src/local/ECDICT-LICENSE.txt "$out/"
