export default {
  async fetch(request, env) {
    const cors = {
      "Access-Control-Allow-Origin": "*",
      "Access-Control-Allow-Methods": "POST, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type"
    };
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    if (request.method !== "POST") return Response.json({ error: "POST required" }, { status: 405, headers: cors });

    try {
      const body = await request.json();
      const prompt = String(body.prompt || "").trim();
      if (!prompt) return Response.json({ error: "Prompt is empty" }, { status: 400, headers: cors });

      if (body.type === "image") {
        // Translate and clarify the user's request before sending it to FLUX.
        // Keep the requested subject and attributes; do not invent a different scene.
        const promptResult = await env.AI.run("@cf/meta/llama-3.1-8b-instruct", {
          messages: [
            {
              role: "system",
              content: "You convert user image requests into precise English prompts for an image generator. Preserve the exact requested main subject, color, number, and action. Never replace the subject. Do not add unrelated objects, streets, buildings, landscapes, people, or scenery unless the user asks for them. For a request for a gray cat, explicitly say one gray cat is the main subject. Describe a photorealistic image when the user asks for a photo. Output only the final image prompt in English, no commentary."
            },
            { role: "user", content: prompt }
          ],
          max_tokens: 180
        });
        const enhancedPrompt = String(promptResult.response || promptResult.result?.response || "").trim();
        if (!enhancedPrompt) throw new Error("Не удалось подготовить запрос для генератора изображений");
        const result = await env.AI.run("@cf/black-forest-labs/flux-1-schnell", {
          prompt: enhancedPrompt,
          steps: 4
        });
        if (!result || typeof result.image !== "string" || !result.image.length) {
          throw new Error("Cloudflare FLUX вернул пустое изображение");
        }
        // Official Workers AI format for FLUX.1 schnell.
        const dataURI = "data:image/jpeg;base64," + result.image;
        return Response.json({ dataURI, image: dataURI }, { headers: cors });
      }

      const messages = Array.isArray(body.messages) ? body.messages : [{ role: "user", content: prompt }];
      const result = await env.AI.run("@cf/meta/llama-3.1-8b-instruct", { messages, max_tokens: 2048 });
      return Response.json({ answer: result.response || result.result?.response || JSON.stringify(result) }, { headers: cors });
    } catch (error) {
      return Response.json({ error: error?.message || "Cloudflare AI error" }, { status: 500, headers: cors });
    }
  }
};