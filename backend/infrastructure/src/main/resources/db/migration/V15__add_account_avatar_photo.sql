ALTER TABLE accounts ADD COLUMN avatar_photo BYTEA;

ALTER TABLE accounts ADD CONSTRAINT account_avatar_photo_valid CHECK (
    (avatar = 'photo' AND avatar_photo IS NOT NULL AND octet_length(avatar_photo) BETWEEN 1 AND 32768)
    OR (avatar <> 'photo' AND avatar_photo IS NULL)
);
