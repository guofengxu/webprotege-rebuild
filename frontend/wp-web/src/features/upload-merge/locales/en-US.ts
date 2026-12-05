import type zhCN from "./zh-CN";

const enUS = {
  uploadMerge: {
    action: "Upload and merge",
    title: "Upload and merge into project",
    file: "Ontology file",
    fileRequired: "Choose an ontology file",
    mode: "Merge method",
    modeNewVersion: "Merge as a new version",
    modeNewVersionHint:
      "Pair project and uploaded ontologies by IRI, compute axiom additions and deletions, then write them as one revision.",
    modeAdditions: "Additions only",
    modeAdditionsHint:
      "Append axioms from the upload to the chosen target ontology without deleting existing content.",
    targetOntology: "Target ontology",
    targetRequired: "Choose a target ontology",
    ontologyOption: "{name} ({count} axioms)",
    uploadPreview: "Upload and preview",
    uploadProgress: "Upload progress",
    uploadCancel: "Cancel",
    empty: "There is nothing to merge",
    close: "Close",
    cancel: "Cancel",
    apply: "Apply",
    description: "Description (optional)",
    addedAxiomCount: "Added axioms {count}",
    removedAxiomCount: "Removed axioms {count}",
    addedAnnotationCount: "Added annotations {count}",
    removedAnnotationCount: "Removed annotations {count}",
    addedAxioms: "Added axioms",
    removedAxioms: "Removed axioms",
    unmatchedUploads: "Unmatched uploaded ontologies",
    truncated: "Showing the first 200 only",
    projectChanged: "The project changed after this preview",
    repreview: "Preview again",
    applySuccess: "Applied as revision {revision}",
    tooLargeHint:
      "The file exceeds the server size limit (200MB by default)",
    aborted: "Upload cancelled",
  },
} satisfies typeof zhCN;

export default enUS;
