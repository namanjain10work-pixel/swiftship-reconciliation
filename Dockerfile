FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src src
COPY FINDINGS.md .
RUN mvn -B package
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/swiftship-1.0.jar app.jar
USER 10001
EXPOSE 8000
ENTRYPOINT ["java","-Xmx240m","-XX:TieredStopAtLevel=1","-jar","app.jar"]
