tasks.register("check") {
    group = "verification"
    description = "Запускает проверки всех независимых Gradle-модулей"
    dependsOn(
        gradle.includedBuild("person-service").task(":check"),
        gradle.includedBuild("person-client").task(":build"),
        gradle.includedBuild("individuals-api").task(":check"),
    )
}

tasks.register("openApiValidate") {
    group = "verification"
    description = "Проверяет OpenAPI-контракты всех независимых Gradle-модулей"
    dependsOn(
        gradle.includedBuild("person-service").task(":openApiValidate"),
        gradle.includedBuild("person-client").task(":openApiValidate"),
        gradle.includedBuild("individuals-api").task(":openApiValidate"),
    )
}

tasks.register("test") {
    group = "verification"
    description = "Запускает тесты всех независимых Gradle-модулей"
    dependsOn(
        gradle.includedBuild("person-service").task(":test"),
        gradle.includedBuild("person-client").task(":test"),
        gradle.includedBuild("individuals-api").task(":test"),
    )
}
