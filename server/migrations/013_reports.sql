-- Keep old packets readable. An old backup has neither a key nor a report.
ALTER TABLE rides_private.tracks
    ADD COLUMN record_key uuid,
    ADD COLUMN report bytea,
    ADD CONSTRAINT report_pair CHECK ((report IS NULL) = (record_key IS NULL)
      AND (report IS NULL OR octet_length(report) BETWEEN 1 AND 262144)),
    ADD CONSTRAINT one_report_per_record UNIQUE (rider,record_key);
GRANT INSERT(record_key,report), UPDATE(record_key,report) ON rides_private.tracks TO ridge_auth;
