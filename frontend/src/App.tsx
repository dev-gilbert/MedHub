export default function App() {
  return (
    <main className="app-shell">
      <header className="topbar">
        <a className="brand" href="/" aria-label="MedHub home">
          <span className="brand-mark" aria-hidden="true">M</span>
          <span>MedHub</span>
        </a>
        <span className="environment-label">Platform foundation</span>
      </header>
      <section className="welcome" aria-labelledby="welcome-title">
        <p className="eyebrow">Healthcare operations, connected</p>
        <h1 id="welcome-title">A clearer foundation for better care.</h1>
        <p className="intro">
          MedHub is being built around reliable patient information, secure
          workflows and connected healthcare teams.
        </p>
        <div className="status-panel" role="status">
          <span className="status-dot" aria-hidden="true" />
          <div>
            <strong>Development workspace</strong>
            <p>The application shell is ready for the first platform modules.</p>
          </div>
        </div>
      </section>
      <footer>MedHub · Rwanda-first healthcare information platform</footer>
    </main>
  );
}
