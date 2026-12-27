import { useEffect, useState } from 'react';
import config from '../config';

/**
 * 대시보드 아래쪽 조회 전용 패널의 데이터를 불러옵니다. refreshKey가 바뀔 때마다 다시 읽고,
 * 실패하면 마지막으로 읽은 값을 둔 채 failed로 알립니다("없음"으로 보이지 않게).
 */
export default function usePolledPanel(path, { adminToken, onAuthError, refreshKey, isReadable }) {
    const [data, setData] = useState(null);
    const [failed, setFailed] = useState(false);

    useEffect(() => {
        const controller = new AbortController();
        fetch(`${config.API_BASE_URL}${path}`, {
            headers: { Authorization: `Bearer ${adminToken}` },
            signal: controller.signal,
        }).then(async response => {
            if (response.status === 401 || response.status === 403) {
                onAuthError();
                return;
            }
            const body = response.ok ? await response.json() : null;
            if (!isReadable(body)) throw new Error('unreadable');
            setData(body);
            setFailed(false);
        }).catch(() => {
            if (!controller.signal.aborted) setFailed(true);
        });
        return () => controller.abort();
    }, [path, adminToken, refreshKey]);

    return { data, failed };
}
