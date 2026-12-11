JAVA_HOME=~/.sdkman/candidates/java/25.0.1-graal/ mvn -Pnative clean install -Dmaven.test.skip
cp target/rvn rvn
