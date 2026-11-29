FROM maven:3-eclipse-temurin-25-noble AS source
WORKDIR /build
COPY pom.xml .
COPY src/main src/main

FROM source AS tests
COPY src/test src/test
CMD ["mvn", "-B", "verify"]

FROM source AS build
RUN mvn -B -Dmaven.test.skip=true package

FROM eclipse-temurin:25-jre-noble AS runtime
WORKDIR /app
COPY --from=build /build/target/*.jar /app/aggregator.jar
COPY --from=build /build/target/classes/com/fancode/aggregator/assignment/mock/ /app/classes/com/fancode/aggregator/assignment/mock/
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java"]
CMD ["-jar", "/app/aggregator.jar"]
