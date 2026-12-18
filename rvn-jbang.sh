#!/bin/bash
PWD=`pwd`
cd `dirname $0`
JAVA_HOME=/home/wozza/.sdkman/candidates/java/25.0.1-graal
JBANG_HOME=/home/wozza/.sdkman/candidates/jbang/current/
PATH=$JAVA_HOME/bin:$JBANG_HOME/bin:$PATH
export PATH
#--offline
SRC=src/main/java
# stdout/stderr are teed to /tmp/rvn.log (ansi stripped) by Rvn.teeToLog()
jbang --fresh --quiet --sources $SRC ${SRC}/rvn/Rvn.java $@
 
