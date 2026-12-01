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
            "watch"
        })
package wprebuild.app.web;
