resource "ovh_cloud_storage_object_bucket" "backup" {
  service_name = var.cloud_project_id
  name         = var.backup.bucket
  region       = var.backup.region

  encryption = { algorithm = "AES256" }
  # An overwritten backup stays recoverable until the lifecycle rule removes the old version.
  versioning = { status = "ENABLED" }

  lifecycle {
    prevent_destroy = true
  }
}

resource "ovh_cloud_storage_object_bucket_lifecycle" "backup" {
  service_name = var.cloud_project_id
  bucket_id    = ovh_cloud_storage_object_bucket.backup.id

  rules = [
    {
      id                                = "expire-backups"
      status                            = "ENABLED"
      expiration                        = { days = var.backup.retention_days }
      noncurrent_version_expiration     = { noncurrent_days = 7 }
      abort_incomplete_multipart_upload = { days_after_initiation = 1 }
    },
    {
      id         = "remove-delete-markers"
      status     = "ENABLED"
      expiration = { expired_object_delete_marker = true }
    },
  ]
}

# The server's own user. It does not own the bucket, and it can add and read backups but not delete
# them, so somebody who takes over the server cannot destroy the backups as well.
resource "ovh_cloud_project_user" "backup" {
  service_name = var.cloud_project_id
  description  = "${var.server.name} backups"
  role_names   = ["objectstore_operator"]
}

resource "ovh_cloud_project_user_s3_credential" "backup" {
  service_name = var.cloud_project_id
  user_id      = ovh_cloud_project_user.backup.id
}

resource "ovh_cloud_project_user_s3_policy" "backup" {
  service_name = var.cloud_project_id
  user_id      = ovh_cloud_project_user.backup.id
  policy = jsonencode({
    Statement = [{
      Sid    = "AddAndReadBackups"
      Effect = "Allow"
      Action = ["s3:PutObject", "s3:GetObject", "s3:ListBucket", "s3:GetBucketLocation", "s3:AbortMultipartUpload"]
      Resource = [
        "arn:aws:s3:::${var.backup.bucket}",
        "arn:aws:s3:::${var.backup.bucket}/*",
      ]
    }]
  })
}
