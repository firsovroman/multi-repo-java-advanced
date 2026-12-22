tasks.register("check") {
    group = "verification"
    description = "Запускает проверки всех независимых Gradle-модулей"
    dependsOn(
        gradle.includedBuild("person-service").task(":check"),
        gradle.includedBuild("person-client").task(":build"),
        gradle.includedBuild("individuals-api").task(":check"),
    )
}
