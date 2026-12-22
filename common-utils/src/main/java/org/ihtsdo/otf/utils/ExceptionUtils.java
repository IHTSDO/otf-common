package org.ihtsdo.otf.utils;

import java.io.PrintWriter;
import java.io.StringWriter;

public class ExceptionUtils {
	
	public static String getExceptionCause(String msg, Throwable t) {
		String reason = t.getMessage();
		if (reason == null || reason.equals("remove")) {
			String clazz = t.getClass().getSimpleName();
			String location = t.getStackTrace()[0].toString();
			reason = clazz + " at " + location;
		}
		//Wrapping exceptions often include their cause's message in their own, so don't repeat it,
		//but do carry on down the chain as the cause's own causes may not have been reported yet
		String fullMsg = msg.endsWith(reason) ? msg : msg + " due to: " + reason;
		if (t.getCause() != null) {
			fullMsg = getExceptionCause(fullMsg, t.getCause());
		}
		return fullMsg;
	}

	public static String getStackTrace(Exception e) {
		StringWriter sw = new StringWriter();
		PrintWriter pw = new PrintWriter(sw);
		e.printStackTrace(pw);
		return sw.toString();
	}
	
}
