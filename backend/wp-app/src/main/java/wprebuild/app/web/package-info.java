@org.springframework.modulith.ApplicationModule(
        displayName = "web",
        allowedDependencies = {
            "shared",
            "access",
            "bus",
            "project",
            "revision",
            "ontology",
            "ontology :: dto",
            "form",
            "discussion",
            "search",
            "events",
            "migration",
            "projection",
            "integration",
            "watch",
            "tag",
            "proposal",
            "cluster"
        })
package wprebuild.app.web;
