#!/usr/bin/env bash
# One-time AWS setup for automated reviewer-demo deployment from GitHub Actions (docs/CICD_ARCHITECTURE.md).
# Run by an AWS administrator of the account, with the AWS CLI, in a shell they trust. Read it first.
#
# It creates, in ap-south-2 only:
#   1. the GitHub OIDC identity provider (if the account has none),
#   2. the SSM document Continuum-DeployReviewerDemo (fixed commands; the only input is a 40-hex commit),
#   3. the IAM role continuum-github-deploy, assumable ONLY by GitHub Actions jobs of repository
#      gokulraj9488/CONTINUUM running in its "reviewer-demo" environment,
#   4. an inline policy allowing that role to run that one document on that one instance, and to read the result.
#
# It does not touch any other instance (Broks Forge is not referenced), opens no port, enables no SSH and creates no
# long-lived access key. Nothing secret is printed.
#
#   ops/aws/setup-deploy-access.sh [instance-id]
set -euo pipefail

REGION=ap-south-2
REPO_SLUG=gokulraj9488/CONTINUUM
ENVIRONMENT=reviewer-demo
INSTANCE_ID="${1:-i-0dafbc12a9200bda4}"
ROLE=continuum-github-deploy
DOCUMENT=Continuum-DeployReviewerDemo
HERE="$(cd "$(dirname "$0")" && pwd)"

ACCOUNT="$(aws sts get-caller-identity --query Account --output text)"
echo "Account $ACCOUNT, region $REGION, instance $INSTANCE_ID"

# Safety: the instance must be the CONTINUUM reviewer demo.
NAME="$(aws ec2 describe-instances --region "$REGION" --instance-ids "$INSTANCE_ID" \
  --query "Reservations[0].Instances[0].Tags[?Key=='Name'].Value | [0]" --output text)"
if [[ "$NAME" != "continuum-reviewer-demo" ]]; then
  echo "Instance $INSTANCE_ID is named '$NAME', not continuum-reviewer-demo: stopping." >&2
  exit 1
fi

# 1. GitHub OIDC provider
PROVIDER_ARN="arn:aws:iam::$ACCOUNT:oidc-provider/token.actions.githubusercontent.com"
if ! aws iam get-open-id-connect-provider --open-id-connect-provider-arn "$PROVIDER_ARN" >/dev/null 2>&1; then
  aws iam create-open-id-connect-provider --url https://token.actions.githubusercontent.com \
    --client-id-list sts.amazonaws.com >/dev/null
  echo "Created the GitHub OIDC provider"
fi

# 2. SSM document
if aws ssm describe-document --region "$REGION" --name "$DOCUMENT" >/dev/null 2>&1; then
  aws ssm update-document --region "$REGION" --name "$DOCUMENT" --document-version '$LATEST' \
    --content "file://$HERE/deploy-document.json" --document-format JSON >/dev/null || true
  VERSION="$(aws ssm describe-document --region "$REGION" --name "$DOCUMENT" --query Document.LatestVersion --output text)"
  aws ssm update-document-default-version --region "$REGION" --name "$DOCUMENT" --document-version "$VERSION" >/dev/null
else
  aws ssm create-document --region "$REGION" --name "$DOCUMENT" --document-type Command \
    --content "file://$HERE/deploy-document.json" --document-format JSON >/dev/null
fi
echo "SSM document $DOCUMENT is in place"

# 3. Role, trusted only by this repository's reviewer-demo environment
TRUST="$(cat <<JSON
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Principal": {"Federated": "$PROVIDER_ARN"},
    "Action": "sts:AssumeRoleWithWebIdentity",
    "Condition": {
      "StringEquals": {
        "token.actions.githubusercontent.com:aud": "sts.amazonaws.com",
        "token.actions.githubusercontent.com:sub": "repo:$REPO_SLUG:environment:$ENVIRONMENT"
      }
    }
  }]
}
JSON
)"
if aws iam get-role --role-name "$ROLE" >/dev/null 2>&1; then
  aws iam update-assume-role-policy --role-name "$ROLE" --policy-document "$TRUST"
else
  aws iam create-role --role-name "$ROLE" --assume-role-policy-document "$TRUST" \
    --description "CONTINUUM reviewer-demo deployment from GitHub Actions (SSM, one instance, one document)" \
    --max-session-duration 3600 >/dev/null
fi

# 4. Least privilege: run the one document on the one instance; read invocation results.
POLICY="$(cat <<JSON
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "RunTheDeployDocumentOnTheReviewerDemoOnly",
      "Effect": "Allow",
      "Action": "ssm:SendCommand",
      "Resource": [
        "arn:aws:ssm:$REGION:$ACCOUNT:document/$DOCUMENT",
        "arn:aws:ec2:$REGION:$ACCOUNT:instance/$INSTANCE_ID"
      ]
    },
    {
      "Sid": "ReadDeploymentResults",
      "Effect": "Allow",
      "Action": ["ssm:GetCommandInvocation", "ssm:ListCommandInvocations"],
      "Resource": "*"
    }
  ]
}
JSON
)"
aws iam put-role-policy --role-name "$ROLE" --policy-name continuum-reviewer-demo-deploy --policy-document "$POLICY"

echo
echo "Done. Set these GitHub repository variables (Settings > Secrets and variables > Actions > Variables):"
echo "  AWS_DEPLOY_ROLE_ARN    = arn:aws:iam::$ACCOUNT:role/$ROLE"
echo "  CONTINUUM_INSTANCE_ID  = $INSTANCE_ID"
echo "  AWS_REGION             = $REGION"
echo "No secret is needed: GitHub Actions authenticates with short-lived OIDC credentials."
