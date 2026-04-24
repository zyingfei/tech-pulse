interface AuthNeededCardProps {
  signInUrl: string | null;
}

export const AuthNeededCard = ({ signInUrl }: AuthNeededCardProps) => {
  if (!signInUrl) {
    return null;
  }

  return (
    <div className="authNeededCard" role="status">
      <div>
        <strong>Sign in to TechPulse Alpha</strong>
        <p className="muted">Your Cloudflare Access session is missing or expired.</p>
      </div>
      <button
        className="button buttonSecondary"
        onClick={() => window.open(signInUrl, '_blank', 'noopener,noreferrer')}
        type="button"
      >
        Sign in to TechPulse Alpha
      </button>
    </div>
  );
};
