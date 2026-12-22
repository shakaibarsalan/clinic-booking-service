FROM maven:3-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q package -DskipTests

FROM eclipse-temurin:25-jre
COPY --from=build /src/target/booking.jar /booking.jar
USER nobody
EXPOSE 8080
CMD ["java", "-jar", "/booking.jar"]
