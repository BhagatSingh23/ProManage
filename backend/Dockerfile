FROM maven:3.9.9-eclipse-temurin-21-alpine AS build
WORKDIR /workspace

COPY pom.xml .
RUN mvn -B -q -DincludeScope=runtime dependency:resolve

COPY src ./src
RUN mvn -B package -DskipTests

FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

RUN addgroup -S promanage && adduser -S promanage -G promanage
COPY --from=build /workspace/target/promanage-backend-*.jar /app/app.jar
RUN chown root:promanage /app /app/app.jar && chmod 0550 /app && chmod 0440 /app/app.jar

USER promanage
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
