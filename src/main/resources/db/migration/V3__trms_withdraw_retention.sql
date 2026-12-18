-- 바로바로 user_db V3 (2026-12-18) · 약관 동의 코드에 탈퇴 보관 동의를 더함
-- 탈퇴할 때 받는 "서명한 차용증 · 기록 보관 동의"(USR-10, API-USR-22 retentionConsent)를 약관 동의 이력에 남긴다.
-- 허용 코드만 하나 늘리므로 기존 행은 그대로 통과한다. 동의 문구 판은 trms_ver에 적는다.
ALTER TABLE tb_trms_agre_l
  DROP CONSTRAINT ck_trms_agre_trms_cd,
  ADD CONSTRAINT ck_trms_agre_trms_cd CHECK (trms_cd IN ('SERVICE', 'PRIVACY', 'ESIGN', 'OPENBANKING_INQUIRY', 'OPENBANKING_WITHDRAW', 'WITHDRAW_RETENTION'));
