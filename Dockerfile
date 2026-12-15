FROM eclipse-temurin:21-jre
WORKDIR /app
ENV SERVER_PORT=8080
COPY build/libs/*-SNAPSHOT.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
