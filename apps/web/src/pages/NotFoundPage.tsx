import { Link } from 'react-router-dom';

export function NotFoundPage() {
  return (
    <section className="ks-panel" style={{ textAlign: 'center', padding: '48px 20px' }}>
      <h1 className="ks-page-title" style={{ marginBottom: 10 }}>
        页面不存在（404）
      </h1>
      <p style={{ color: 'var(--ks-text-secondary)', marginBottom: 20 }}>
        你访问的路径未匹配到 KiraStream Web 端的任何页面。
      </p>
      <Link to="/" className="ks-btn ks-btn-primary">
        返回首页
      </Link>
    </section>
  );
}
