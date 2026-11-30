# Jenkins with what the pipeline needs: Java 25 for the build and tests, and the Docker CLI to redeploy.
FROM jenkins/jenkins:lts-jdk21
USER root
COPY --from=eclipse-temurin:25-jdk /opt/java/openjdk /opt/jdk-25
COPY --from=docker:cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=docker/compose-bin:latest /docker-compose /usr/libexec/docker/cli-plugins/docker-compose
RUN jenkins-plugin-cli --plugins git workflow-aggregator github junit
USER jenkins
