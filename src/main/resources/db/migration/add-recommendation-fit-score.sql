-- 이전 원점수와 순위는 보존하고 새 추천의 표시 점수를 저장한다.
ALTER TABLE recommendation ADD COLUMN IF NOT EXISTS fit_score DECIMAL(4,1);
