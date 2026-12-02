@org.springframework.modulith.ApplicationModule(
        displayName = "web",
        allowedDependencies = {
            "shared",
            "access",
            "bus",
            "project",
            "revision",
            "ontology",
            "form",
            "discussion",
            "search",
            "events",
            "migration",
            "projection",
            "integration",
            "watch",
            "tag"
        })
package wprebuild.app.web;
