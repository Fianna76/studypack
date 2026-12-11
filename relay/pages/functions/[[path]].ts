// Pages front door for the StudyPack relay: campus networks (eduroam at University of Galway) block *.workers.dev,
// so this pages.dev site passes every request, WebSockets included, to the studypack-relay Worker.
interface Env { RELAY: { fetch: (r: Request) => Promise<Response> } }
export const onRequest = ({ request, env }: { request: Request; env: Env }) => env.RELAY.fetch(request);
