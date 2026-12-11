# ビルドも実行も IBM Semeru Runtime（OpenJ9）の Java 21 を使う
FROM docker.io/library/maven:3.10-ibm-semeru-21-noble AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B package -DskipTests

FROM docker.io/library/ibm-semeru-runtimes:open-21-jre-noble
WORKDIR /app
COPY --from=build /app/target/quarkus-app/ ./quarkus-app/
EXPOSE 8080
CMD ["java", "-jar", "quarkus-app/quarkus-run.jar"]
