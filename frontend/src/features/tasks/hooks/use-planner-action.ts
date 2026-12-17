import { useEffect, useRef, useState } from 'react';

/** 중복 클릭과 폐기된 화면의 응답을 차단한다. 쓰기 요청을 자동 재전송하지 않는다. */
export function usePlannerAction<T>() {
  const mounted = useRef(false); const locked = useRef(false); const revision = useRef(0); const lockOwner = useRef<number | null>(null);
  const [pending, setPending] = useState(false);
  const [result, setResult] = useState<{ data: T | null; error: unknown } | null>(null);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; revision.current += 1; }; }, []);
  function invalidate() { revision.current += 1; setResult(null); }
  /** 읽기 전용 조회만 폐기한다. 쓰기 요청은 결과 확인이 필요한 경우 이 메서드를 사용하면 안 된다. */
  function discardReadOnlyRequest() {
    revision.current += 1;
    locked.current = false;
    lockOwner.current = null;
    setPending(false);
    setResult(null);
  }
  async function run(request: () => Promise<T>, onSuccess?: (value: T) => void) {
    if (locked.current) return;
    locked.current = true; const current = ++revision.current; lockOwner.current = current; setPending(true); setResult(null);
    try {
      const value = await request();
      if (mounted.current && current === revision.current) { setResult({ data: value, error: null }); onSuccess?.(value); }
    } catch (error: unknown) {
      if (mounted.current && current === revision.current) setResult({ data: null, error });
    } finally {
      if (lockOwner.current === current) {
        locked.current = false;
        lockOwner.current = null;
        if (mounted.current) setPending(false);
      }
    }
  }
  return { pending, data: result?.data ?? null, error: result?.error ?? null, run, invalidate, discardReadOnlyRequest };
}
