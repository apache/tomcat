# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Apache Tomcat (https://github.com/apache/tomcat), a Jakarta EE servlet container.
# Scanner contract: this Dockerfile is built with the Tomcat checkout as the build
# context, so the source tree is at /src. The network is available while this image
# builds and is removed afterwards, so everything the offline scan needs is fetched
# here.

FROM eclipse-temurin:25-jdk-noble

ENV DEBIAN_FRONTEND=noninteractive \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    JAVA_HOME=/opt/java/openjdk

# BUILDING.txt requires Ant 1.10.2 or later. The Apache binary distribution is used
# rather than the Debian package because Debian splits Ant's optional tasks, which
# include the junit task the test harness needs, into a separate package.
ARG ANT_VERSION=1.10.15
ARG ANT_SHA512=d78427aff207592c024ff1552dc04f7b57065a195c42d398fcffe7a0145e8d00cd46786f5aa52e77ab0fdf81334f065eb8011eecd2b48f7228e97ff4cb20d16c
RUN apt-get update && apt-get install -y --no-install-recommends \
      ca-certificates curl git \
    && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL "https://archive.apache.org/dist/ant/binaries/apache-ant-${ANT_VERSION}-bin.tar.gz" \
         -o /tmp/ant.tar.gz \
    && echo "${ANT_SHA512}  /tmp/ant.tar.gz" | sha512sum -c - \
    && tar -xzf /tmp/ant.tar.gz -C /opt \
    && ln -s "/opt/apache-ant-${ANT_VERSION}/bin/ant" /usr/local/bin/ant \
    && rm /tmp/ant.tar.gz

COPY . /src
WORKDIR /src

# Tomcat downloads its build-time dependencies (ECJ, JUnit, JaCoCo, ...) into
# base.path the first time they are needed. Put that cache inside the image and
# make it the default for every later ant run, so tests can be compiled and run
# without network access. build.properties is gitignored, so the checkout's
# tracked files are not modified.
ENV TOMCAT_BUILD_LIBS=/opt/tomcat-build-libs
RUN printf 'base.path=%s\n' "$TOMCAT_BUILD_LIBS" > /src/build.properties

# Compile the main and test sources, downloading everything they need. This step
# is strict: a compile error fails the build instead of producing a broken image.
RUN ant -noinput test-compile

# Cache the Checkstyle tooling and run it. The patch guidelines ask reporters to
# keep `ant validate` passing, so the jars must be present for the offline scan.
RUN ant -noinput -Dexecute.validate=true validate \
    || echo "WARNING: Checkstyle reported failures"

# Run one self-contained test class with the default configuration, i.e. exactly
# the command an agent will use. A failing test must not abort the build, per the
# scanner contract.
RUN ant -noinput test -Dtest.entry=org.apache.catalina.startup.TestTomcat \
    || echo "WARNING: the smoke test reported failures"

# A missing report means the test harness itself is broken (for example a missing
# optional Ant task), which should fail the build rather than be hidden above.
RUN test -n "$(find /src/output -name 'TEST-*TestTomcat*' -print -quit)"

# Individual tests are run after this image is built as, for example:
#   ant -noinput test -Dtest.entry=org.apache.catalina.connector.TestCoyoteAdapter
