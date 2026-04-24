import { render, screen, fireEvent } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthNeededCard } from '../../../src/sidepanel/components/AuthNeededCard';

describe('AuthNeededCard', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('renders nothing until auth is required', () => {
    const { container } = render(<AuthNeededCard signInUrl={null} />);

    expect(container).toBeEmptyDOMElement();
    expect(screen.queryByText('Sign in to TechPulse Alpha')).not.toBeInTheDocument();
  });

  it('renders the alpha sign-in action when auth is required', () => {
    const openSpy = vi.fn();
    vi.stubGlobal('open', openSpy);

    render(<AuthNeededCard signInUrl="https://alpha.techpulse.example" />);

    fireEvent.click(screen.getByRole('button', { name: 'Sign in to TechPulse Alpha' }));

    expect(screen.getByText('Your Cloudflare Access session is missing or expired.')).toBeInTheDocument();
    expect(openSpy).toHaveBeenCalledWith(
      'https://alpha.techpulse.example',
      '_blank',
      'noopener,noreferrer',
    );
  });
});
