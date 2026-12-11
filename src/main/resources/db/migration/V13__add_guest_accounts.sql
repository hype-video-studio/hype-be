ALTER TABLE users
    MODIFY google_sub VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NULL,
    MODIFY email VARCHAR(320) NULL,
    ADD guest_number CHAR(7) CHARACTER SET ascii COLLATE ascii_bin UNIQUE,
    ADD guest_name VARCHAR(40),
    ADD guest_password_hash VARCHAR(60) CHARACTER SET ascii,
    ADD CONSTRAINT chk_users_identity CHECK (
        (google_sub IS NOT NULL AND email IS NOT NULL AND guest_number IS NULL
            AND guest_name IS NULL AND guest_password_hash IS NULL)
        OR (google_sub IS NULL AND email IS NULL AND guest_number IS NOT NULL
            AND guest_name IS NOT NULL AND guest_password_hash IS NOT NULL)
    );

INSERT INTO users (guest_number, guest_name, guest_password_hash) VALUES
    ('1649458', '황성민', '$2y$10$.0cRjzk94m0IG1UZmu9QFeGPJ92WXBz7.vn1PVQwkc/.e2YygWbim'),
    ('1646242', '하민영', '$2y$10$Tb0i6jk6UXCXm135GbVeu.g1IbLOMMy261/KEF/GyWiWaqnM1/ufa'),
    ('1642472', '최영민', '$2y$10$EK1gR/DfzLUeGOU/xtyOXuBmoH8FArNDOeD4kbGgmETG6wBtglTe6'),
    ('1645065', '정지혁', '$2y$10$ufLYaWLHKBEiWRT5PnR1P.jLCSvoHWYrRBfCQT2BBOj2UFANYQtsC'),
    ('1642981', '장지형', '$2y$10$Ks0QbueFzZN6mjGLtsECXuEeFp9aLBOklqi3XeDb2m6rnclJiP3lG'),
    ('1643984', '이준희', '$2y$10$pYbK66v24AE5eGMSXdi4OuNj5mfACrnCuBFsxkp5aqxWNvynTcYrC'),
    ('1642421', '이가은', '$2y$10$Iac.cN9cJiFUGpT4ENTgoO17vOEavzadS5.V/92yb.yRVzSVgCCcq'),
    ('1640144', '윤종근', '$2y$10$YgM0pYU9BJvxEVx7cl0jT.adrUPNfuue3pNjjWcsRpj0WDu/FA7rW'),
    ('1649119', '양유진', '$2y$10$/sAayCbDO1ASqxGxj3QWQ.dMrC/BtRcVGnKvnLyw05bicud2AtZiO'),
    ('1648473', '심수민', '$2y$10$d7327/AA5piVSRgJdQ7Ja.KEuRDaZFVpYKPMsRqCVfCNj6TFCL6Si'),
    ('1640153', '서산', '$2y$10$eami1KfxvT6X7EaHUix1TOOLH4/qGs5nc11RiiAlBk/OqcgHyNnga'),
    ('1641483', '배형준', '$2y$10$Utrft6HPe/pCW1bT50tYiuMXRiBpSSqMQywwEaU.HLk3CCbbaz9bG'),
    ('1648914', '박장한', '$2y$10$MSY8XGiPqQlnKkE.r3ZzCOuGUnP14VXLHHmZmeR79M2Jgn7ekdIja'),
    ('1647293', '박미르', '$2y$10$0eeJByYGge1AzflM2EzOOOaJTVjlj1.P5q6ToVWD1FfSAmRPtVCTG'),
    ('1647757', '김원희', '$2y$10$LdO5OFuTMWCa8Gj3VFoZceQ2t7pfIaK3xOpE6CiTmGZ/TGiDMzgey'),
    ('1645612', '김원석', '$2y$10$H565s0fiXfSnF1TIncHJ6.WLo/Qc1TU8YtQT3I2hBFe.GXRFkmx9W'),
    ('1645219', '김영범', '$2y$10$ydpMSuCI7mmkB61qiIkqLutbBtOZ35KnSVHKRBiVpXiMkVSd8i.f2'),
    ('1640133', '김경한', '$2y$10$GoJTH6tmJFViGhKaUhLL6.GCUeSRoDN2HPjZD2cbWL1IW3.POxHCK'),
    ('1648035', '고아라', '$2y$10$7KdEcfum8EUEYwFlJ.53mux/eEbsBrErRgWbeEGwAm7dGAJjAOOLe'),
    ('1643716', '강현준', '$2y$10$iDUpCeQSKkvsl3ubSjco8.jgWmeVPWaDYnZmnsRN5l/chlFdVMrCi'),
    ('1647021', '강상택', '$2y$10$qBomFiDdriLci8GXzkcdueu7R2unlrqHCTjqWIHwoud6HrkmZLAfC');
