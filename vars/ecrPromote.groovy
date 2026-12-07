/**
 * Part of an APPROVED prod promotion (prodApproval): every image of this build also gets the tag prod-<sha> in ECR.
 * - It marks what was promoted, visible in the ECR console and `aws ecr describe-images`.
 * - It protects it: the ECR lifecycle policy (infra/terraform/stacks/shared) keeps the last 5 prod-* images before
 *   the "keep the last 15 of anything" rule, so a rollback target never expires because many unapproved main builds
 *   followed it.
 *
 * Re-tagging without moving layers (AWS' documented way): read the manifest of :<sha> with batch-get-image and
 * put-image it again under the new tag. The manifest goes through a shell variable, so its bytes and therefore its
 * digest stay exactly the same (`$(...)` drops only the trailing newline that --output text adds). A tag that
 * already exists (a re-run) is fine. A missing :<sha> fails: that build never reached ECR.
 * Sets env.CI_ECR_PROD.
 */
def call() {
    ciStep {
        def cfg = seatlockConfig()
        String tag = cfg.ecr.prodTagPrefix + env.GIT_SHA
        withCredentials([string(credentialsId: cfg.ecr.accessKeyId, variable: 'AWS_ACCESS_KEY_ID'),
                         string(credentialsId: cfg.ecr.secretKey, variable: 'AWS_SECRET_ACCESS_KEY')]) {
            for (Map svc : cfg.services) {
                String repo = "${cfg.imagePrefix}/${svc.name}"
                withEnv(["AWS_DEFAULT_REGION=${cfg.ecr.region}", 'AWS_EC2_METADATA_DISABLED=true',
                         "REPO=${repo}", "SHA=${env.GIT_SHA}", "TAG=${tag}"]) {
                    sh label: "ECR ${repo}:${tag}", script: '''
                        set -eu
                        manifest=$(aws ecr batch-get-image --repository-name "$REPO" --image-ids imageTag="$SHA" \
                                     --query 'images[0].imageManifest' --output text)
                        media=$(aws ecr batch-get-image --repository-name "$REPO" --image-ids imageTag="$SHA" \
                                  --query 'images[0].imageManifestMediaType' --output text)
                        if [ -z "$manifest" ] || [ "$manifest" = None ]; then
                            echo "ECR has no $REPO:$SHA: this build's images were not pushed to ECR" >&2
                            exit 1
                        fi
                        if out=$(aws ecr put-image --repository-name "$REPO" --image-tag "$TAG" \
                                   --image-manifest "$manifest" --image-manifest-media-type "$media" 2>&1); then
                            echo "$REPO:$TAG added"
                        elif printf '%s' "$out" | grep -q ImageAlreadyExistsException; then
                            echo "$REPO:$TAG already there"
                        else
                            printf '%s\\n' "$out" >&2
                            exit 1
                        fi
                    '''
                }
            }
        }
        env.CI_ECR_PROD = "${tag} on ${cfg.services.size()} images".toString()
    }
}
