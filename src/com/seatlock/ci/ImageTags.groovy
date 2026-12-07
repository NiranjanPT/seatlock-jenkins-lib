package com.seatlock.ci

import com.cloudbees.groovy.cps.NonCPS

/** Image references: <registry>/<prefix>/<name>:<tag>, e.g. localhost:8092/seatlock/gateway:1a2b3c4. */
class ImageTags implements Serializable {

    @NonCPS
    static String ref(String registry, String prefix, String name, String tag) {
        return "${registry}/${prefix}/${name}:${tag}".toString()
    }

    /** "localhost:8092/seatlock/gateway:1a2b3c4" -> "localhost:8092/seatlock/gateway" (the registry port is kept) */
    @NonCPS
    static String repository(String ref) {
        int slash = ref.lastIndexOf('/')
        int colon = ref.lastIndexOf(':')
        return colon > slash ? ref.substring(0, colon) : ref
    }

    /**
     * The same repository in another registry: ("localhost:8092/seatlock/gateway", "123.dkr.ecr.r.amazonaws.com")
     * -> "123.dkr.ecr.r.amazonaws.com/seatlock/gateway" (everything after the first "/" is kept)
     */
    @NonCPS
    static String inRegistry(String repository, String registry) {
        return "${registry}/${repository.substring(repository.indexOf('/') + 1)}".toString()
    }

    /** "localhost:8092/seatlock/gateway:1a2b3c4" -> "gateway" */
    @NonCPS
    static String shortName(String ref) {
        String repo = repository(ref)
        return repo.substring(repo.lastIndexOf('/') + 1)
    }

    /** Every reference a build pushes: each image under each tag */
    @NonCPS
    static List<String> allRefs(List<String> builtRefs, List<String> tags) {
        List<String> refs = []
        for (String built : builtRefs) {
            for (String tag : tags) {
                refs << "${repository(built)}:${tag}".toString()
            }
        }
        return refs
    }
}
