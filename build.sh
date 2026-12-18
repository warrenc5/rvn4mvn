JAVA_HOME=~/.sdkman/candidates/java/current mvn -Dgraal.version=25.6.5 -Pnative clean install -Dmaven.test.skip
cp target/rvn rvn
