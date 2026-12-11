# ビルドも実行も IBM Semeru Runtime（OpenJ9）の Java 21 を使う
FROM docker.io/library/maven:3.10-ibm-semeru-21-noble AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B package -DskipTests

FROM docker.io/library/ibm-semeru-runtimes:open-21-jre-noble
WORKDIR /app
COPY --from=build /app/target/app.jar ./app.jar
COPY --from=build /app/target/lib ./lib
EXPOSE 8000
CMD ["java", "-cp", "app.jar:lib/*", "com.example.orchestrator.OrchestratorApp"]
